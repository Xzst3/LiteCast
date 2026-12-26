/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import io.github.jqssun.airplay.renderer.MirrorFrameGate
import java.nio.ByteBuffer
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicInteger

/** Jelly Bean only exposes synchronous input buffer arrays and boolean output release. */
@Suppress("DEPRECATION")
internal class MirrorDecoder(
    private val profile: VideoProfile,
    private val preferSoftware: Boolean,
    private val smoothVideo: Boolean,
    private val stats: (Long, Int, Int, Int, Boolean) -> Unit,
    private val failure: (Long, String) -> Unit
) {
    private val frameLimit = if (profile.height > 1080) 6 * 1024 * 1024 else 3 * 1024 * 1024
    private var outWidth = 0
    private var outHeight = 0
    private var frameCount = 0
    private var since = 0L
    private val pendingBytes = AtomicInteger()
    private val thread = HandlerThread("LiteCast-AVC").apply { start() }
    private val handler = Handler(thread.looper)
    private val pending = AtomicInteger()
    private val health = MirrorHealth(pending, pendingBytes)
    private val gate = MirrorFrameGate(frameLimit)
    private val history = AvcHistory(frameLimit)
    private val pacer: AvcPacer = AvcPacer(handler, profile.fps, { bytes, pts ->
        if (!closing && run != 0L) {
            try { submit(bytes, pts) } catch (e: Exception) { failed(e) }
        }
    }, ::done, history::gap)
    private val smooth get() = smoothVideo && width > height
    private var software = 0L
    private var softwareCalls = 0
    private var softwareMs = 0L
    private var longestSoftwareMs = 0L
    private var softwareLimited = 0
    private var softwareErrors = 0
    private var firstUnanswered = 0L
    private var withoutOutput = 0
    private var instance = 0
    private var instanceStart = 0L
    private var instanceInputs = 0
    private var instanceOutputs = 0
    private var instanceSyncs = 0
    private var inputWaitMs = 0L
    private var maxInputWaitMs = 0L
    private var lastPaint = 0L
    private val pulse = AvcDisplayPulse(::onDisplayTick)
    private var lastReleaseAt = 0L
    private var lastOutputUs = -1L
    private var pressureSince = 0L
    private var maxLead = 0
    private var maxLeadUs = 0L
    private var longWaits = 0
    private var pressurePaints = 0
    private var outputGaps = 0
    private var maxReleaseMs = 0L
    private var lastNotice = 0L
    private var wantRescue = false
    private var attempted = false
    private var rescuedSize: Pair<Int, Int>? = null
    private var firstTimestamp = Long.MIN_VALUE
    private var previousUs = -1L
    @Volatile private var closing = false
    private var run = 0L
    private var target: Surface? = null
    private var width = profile.width
    private var height = profile.height
    private var decoder: MediaCodec? = null
    private var inputs: Array<ByteBuffer>? = null
    private val info = MediaCodec.BufferInfo()
    // Short input bursts and normal decoder reorder depth should not cause
    // repeated 10 ms releases. A blocked input has its own immediate drain path.
    private fun underPressure(): Boolean {
        val count = instanceInputs - instanceOutputs
        val span = previousUs - lastOutputUs
        val growing = count >= 10 && (if (lastOutputUs >= 0L)
            span in 200_000L..1_000_000L else count >= 14)
        if (!growing && count < 20) {
            pressureSince = 0L
            return false
        }
        val now = SystemClock.uptimeMillis()
        if (pressureSince == 0L) pressureSince = now
        return count >= 20 || now - pressureSince >= 80
    }

    private fun onDisplayTick() {
        if (closing || decoder == null || !smooth) return
        try { output(0, onPulse = true) } catch (e: Exception) { failed(e) }
    }

    private fun pollDelay(): Long {
        if (!smooth) return if (profile.fps == 60) 5L else 10L
        val now = SystemClock.uptimeMillis()
        val pressure = underPressure()
        if (!pressure && pulse.recent(now)) return 8L
        // Wake at the next eligible release instead of rounding the guard up
        // to another 5 or 10 ms poll. Never sleep inside the codec callback.
        val remaining = lastReleaseAt + (if (pressure) 10 else 12) - now
        return if (remaining > 0) remaining else 4L
    }

    private val drain = object : Runnable {
        override fun run() {
            if (decoder == null) return
            try { output(0) } catch (e: Exception) { failed(e); return }
            if (!closing && decoder != null) handler.postDelayed(this, pollDelay())
        }
    }

    fun begin(id: Long) {
        handler.post {
            release()
            health.end()
            attempted = false
            rescuedSize = null
            run = id
            health.begin(id)
            width = profile.width
            height = profile.height
            gate.armGate()
        }
    }
    fun size(id: Long, w: Int, h: Int) {
        if (w !in 16..4096 || h !in 16..4096) return
        handler.post {
            if (run != id || width == w && height == h) return@post
            ReceiverLog.event("mirror.resize id=$id old=${width}x$height new=${w}x$h")
            attempted = false
            width = w
            height = h
            release()
            gate.armGate()
            health.step("await-keyframe")
        }
    }
    fun surface(surface: Surface?) {
        handler.post {
            if (surface === target && surface?.isValid == true) return@post
            if (decoder != null || software != 0L) { release(); gate.armGate(); attempted = false }
            target = surface
            health.surface(surface?.isValid == true)
            startIfReady()
        }
    }
    fun data(id: Long, bytes: ByteArray, pts: Long) {
        if (closing) return
        val arrived = health.incoming(bytes.size, pts)
        if (bytes.isEmpty() || bytes.size > frameLimit) { dropped(); return }
        // A format switch can briefly block OMX. Slow the dedicated mirror TCP receiver
        // before dropping compressed reference frames. Never wait on the UI/audio threads.
        if (pending.get() >= 32 || pendingBytes.get() + bytes.size > frameLimit * 2) {
            val until = SystemClock.uptimeMillis() + 40
            while (!closing && SystemClock.uptimeMillis() < until &&
                (pending.get() >= 32 || pendingBytes.get() + bytes.size > frameLimit * 2)) {
                SystemClock.sleep(2)
            }
            if (closing) return
        }
        if (pendingBytes.addAndGet(bytes.size) > frameLimit * 2) {
            pendingBytes.addAndGet(-bytes.size)
            dropped()
            return
        }
        if (pending.incrementAndGet() > 64) {
            pending.decrementAndGet()
            pendingBytes.addAndGet(-bytes.size)
            dropped()
            return
        }
        if (!handler.post {
            var deferred = false
            try {
                if (id != run || run == 0L || closing) return@post
                if (!gate.offer(bytes, pts, false)) {
                    startIfReady()
                } else {
                    // Prime OMX immediately. Only pace established landscape streams, and
                    // stop adding delay if real work has piled up behind an OMX call.
                    val active = smooth && decoder != null && instanceOutputs > 0
                    if (active || pacer.depth > 0) {
                        val allow = active && pending.get() - pacer.depth < 14 && pending.get() < 24
                        deferred = pacer.defer(bytes, pts, arrived, allow, underPressure())
                    }
                    if (!deferred) submit(bytes, pts)
                }
            } catch (e: Exception) { failed(e) }
            finally { if (!deferred) done(bytes.size) }
        }) done(bytes.size)
    }
    private fun done(size: Int) {
        pending.decrementAndGet()
        pendingBytes.addAndGet(-size)
    }
    private fun dropped() {
        health.drop()
        handler.post { pacer.lostPacket() }
    }

    private fun startIfReady() {
        val surface = target ?: return
        if (!surface.isValid || run == 0L || decoder != null || software != 0L || gate.peekFirstKeyframeH265() == null) return
        try {
            val frames = gate.openAndDrain()
            val headers = AvcHeaders.read(frames.first().data)
            var skip = 0
            ReceiverLog.event("codec.begin id=$run size=${width}x$height fps=${profile.fps} " +
                "smooth=$smooth csd=${headers != null} buffered=${frames.size} firstBytes=${frames.first().data.size}")
            // Some early OMX implementations reject optional MediaFormat hints. A retry
            // without them preserves the actual H.264 stream dimensions and timestamps.
            fun open(withHints: Boolean): MediaCodec {
                val format = MediaFormat.createVideoFormat("video/avc", width, height)
                if (withHints) {
                    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                        (width * height * 3 / 4).coerceIn(1024 * 1024, frameLimit))
                    // Moonlight Android v12.1 omits this optional decoder hint on API <23.
                    // AirPlay negotiates its frame rate independently in LegacyAirPlay.
                    if (android.os.Build.VERSION.SDK_INT >= 23) {
                        format.setInteger(MediaFormat.KEY_FRAME_RATE, profile.fps)
                    }
                    headers?.applyTo(format)
                }
                health.step("codec.create")
                instance++
                instanceStart = SystemClock.uptimeMillis()
                instanceInputs = 0
                instanceOutputs = 0
                instanceSyncs = 0
                lastPaint = 0
                lastReleaseAt = 0
                lastOutputUs = -1L
                pressureSince = 0L
                maxLead = 0
                maxLeadUs = 0L
                maxReleaseMs = 0L
                longWaits = 0
                pressurePaints = 0
                outputGaps = 0
                lastNotice = instanceStart
                inputWaitMs = 0
                maxInputWaitMs = 0
                val codec = MediaCodec.createDecoderByType("video/avc")
                decoder = codec
                if (android.os.Build.VERSION.SDK_INT >= 18) {
                    health.step("codec.name")
                    val name = runCatching { codec.name }.getOrNull()
                    ReceiverLog.event("codec.selected id=$run instance=$instance name=$name hints=$withHints " +
                        "fpsHint=${format.containsKey(MediaFormat.KEY_FRAME_RATE)}")
                }
                health.step("codec.configure")
                codec.configure(format, surface, null, 0)
                health.step("codec.start")
                codec.start()
                skip = if (withHints) headers?.skip ?: 0 else 0
                return codec
            }
            outWidth = width
            outHeight = height
            frameCount = 0
            since = SystemClock.elapsedRealtime()
            if (!attempted && (preferSoftware || rescuedSize == (width to height)) && openSoftware(surface)) {
                for (f in frames) feedSoftware(f.data, f.ptsNs, false)
                return
            }
            val codec = try { open(true) } catch (e: Exception) {
                ReceiverLog.problem("codec.retry-without-hints id=$run", e)
                release()
                if (!surface.isValid) { gate.armGate(); return }
                try { open(false) } catch (last: Exception) {
                    ReceiverLog.problem("codec.open-failed id=$run", last)
                    release()
                    if (attempted || !openSoftware(surface)) throw last
                    for (f in frames) feedSoftware(f.data, f.ptsNs, false)
                    return
                }
            }
            health.step("codec.buffers")
            inputs = codec.inputBuffers
            if (smooth) pulse.start()
            health.codec(true)
            ReceiverLog.event("codec.ready id=$run setupMs=${SystemClock.elapsedRealtime() - since} " +
                "inputBuffers=${inputs?.size} csdBytes=$skip")
            for (frame in frames) {
                if (frame.data.size > skip) submit(frame.data, frame.ptsNs, skip)
                else history.keep(frame.data, frame.ptsNs)
                skip = 0
            }
            if (decoder === codec) handler.post(drain)
        } catch (e: Exception) {
            if (surface.isValid) failed(e) else { release(); gate.armGate() }
        }
    }
    private fun canUseSoftware() =
        width <= 2048 && height <= 2048 && width * height <= 2048 * 1152

    private fun openSoftware(surface: Surface): Boolean {
        if (!canUseSoftware() || !surface.isValid) return false
        health.step("codec.software-open")
        software = SoftwareVideo.open(surface)
        if (software == 0L) {
            ReceiverLog.event("software.open-failed id=$run")
            return false
        }
        health.codec(true)
        since = SystemClock.elapsedRealtime()
        lastPaint = 0
        frameCount = 0
        softwareErrors = 0
        softwareCalls = 0
        softwareMs = 0
        longestSoftwareMs = 0
        softwareLimited = 0
        stats(run, width, height, 0, true)
        ReceiverLog.event("software.ready id=$run size=${width}x$height")
        return true
    }

    private fun feedSoftware(data: ByteArray, pts: Long, preroll: Boolean) {
        if (software == 0L || target?.isValid != true) return
        val depth = pending.get()
        val now = SystemClock.uptimeMillis()
        // Do not paint stale replay frames. Limit GPU work under pressure while keeping
        // the reference frames that later P frames depend on.
        val minPaintMs = if (profile.fps == 60 && depth <= 8) 14L else 30L
        val paint = !preroll && (depth <= 3 || now - lastPaint >= minPaintMs)
        health.step("codec.software-feed")
        val result = SoftwareVideo.feed(software, data, pts / 1000, paint, depth > 12 || preroll)
        if (!preroll) {
            val spent = SystemClock.uptimeMillis() - now
            softwareCalls++
            softwareMs += spent
            longestSoftwareMs = maxOf(longestSoftwareMs, spent)
            if (!paint) softwareLimited++
        }
        health.step("software")
        when {
            result >= 0 -> {
                softwareErrors = 0
                if (!preroll) health.input()
                if (result > 0) rendered()
            }
            result == -2 && ++softwareErrors <= 6 ->
                ReceiverLog.event("software.packet-error id=$run count=$softwareErrors")
            else -> {
                ReceiverLog.event("software.error id=$run code=$result")
                throw IllegalStateException("Software decoder error")
            }
        }
    }

    /** This is executed on the decoder thread only. The triggering input is already in history. */
    private fun rescue(reason: String): Boolean {
        val surface = target ?: return false
        if (software != 0L || !canUseSoftware() || !surface.isValid || attempted) return false
        if (!history.ready) {
            if (!wantRescue) ReceiverLog.event("codec.wait-for-idr id=$run reason=$reason")
            wantRescue = true
            return false
        }
        attempted = true
        wantRescue = false
        val replay = history.take()
        ReceiverLog.event("codec.recover id=$run reason=$reason frames=${replay.size} " +
            "queuedWithoutOutput=$withoutOutput pending=${pending.get()}")
        // The queued packets follow the replay in the same AVC stream.
        release(keepQueue = true)
        if (openSoftware(surface)) {
            rescuedSize = width to height
            for (i in replay.indices) {
                if (closing || !surface.isValid) break
                val f = replay[i]
                feedSoftware(f.data, f.ptsNs, i != replay.lastIndex)
            }
            ReceiverLog.event("software.replayed id=$run durationMs=${SystemClock.elapsedRealtime() - since}")
        } else {
            // Only one retry in a given format. A failed EGL setup must not leave the
            // surface without a producer. Rebuild the codec from the same sync boundary.
            gate.armGate()
            for (f in replay) gate.offer(f.data, f.ptsNs, false)
            startIfReady()
        }
        return true
    }

    private fun rendered() {
        lastPaint = SystemClock.uptimeMillis()
        health.output()
        ++frameCount
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - since
        if (elapsed >= 1000) {
            stats(run, outWidth, outHeight, ((frameCount * 1000L + elapsed / 2) / elapsed).toInt(), software != 0L)
            frameCount = 0
            since = now
        }
    }

    private fun submit(bytes: ByteArray, pts: Long, offset: Int = 0) {
        if (software != 0L) { feedSoftware(bytes, pts, false); return }
        val codec = decoder ?: return
        val sync = history.keep(bytes, pts)
        if (wantRescue && sync && rescue("sync-arrived")) return
        health.step("codec.dequeue-input")
        val waitStart = SystemClock.uptimeMillis()
        var idx = codec.dequeueInputBuffer(0)
        val deadline = waitStart + 420
        while (idx < 0 && !closing && SystemClock.uptimeMillis() < deadline) {
            output(2000)
            health.step("codec.dequeue-input")
            idx = codec.dequeueInputBuffer(4000)
        }
        val waited = SystemClock.uptimeMillis() - waitStart
        if (waited >= 16) longWaits++
        inputWaitMs += waited
        maxInputWaitMs = maxOf(maxInputWaitMs, waited)
        if (idx < 0) {
            if (closing || rescue("input-timeout")) return
            health.starved()
            health.step("input-timeout")
            return
        }
        val input = requireNotNull(inputs)[idx]
        input.clear()
        val size = bytes.size - offset
        if (input.remaining() < size) {
            ReceiverLog.event("codec.input-too-large capacity=${input.remaining()} required=$size")
            if (rescue("input-capacity")) return
            throw IllegalStateException("Frame too large")
        }
        input.put(bytes, offset, size)
        health.step("codec.queue-input")
        // Keep Android 4.x vendor timestamps small, monotonic and local to this format.
        if (firstTimestamp == Long.MIN_VALUE) firstTimestamp = pts
        previousUs = maxOf(previousUs + 1, (pts - firstTimestamp) / 1000L)
        codec.queueInputBuffer(idx, 0, size, previousUs, if (sync) MediaCodec.BUFFER_FLAG_SYNC_FRAME else 0)
        instanceInputs++
        maxLead = maxOf(maxLead, instanceInputs - instanceOutputs)
        if (smooth) pulse.onInput()
        if (sync) instanceSyncs++
        health.input()
        if (withoutOutput++ == 0) firstUnanswered = SystemClock.uptimeMillis()
        output(0)
        if (withoutOutput >= 18 && SystemClock.uptimeMillis() - firstUnanswered >= 700) {
            rescue("input-without-output")
        }
    }
    private fun timing() = "inFlight=${instanceInputs - instanceOutputs} peakInFlight=$maxLead " +
        "peakPtsSpanMs=${maxLeadUs / 1000} waits16=$longWaits maxReleaseMs=$maxReleaseMs " +
        "catchUp=$pressurePaints gaps65=$outputGaps " + pulse.summary() + " " + pacer.summary()

    private fun output(waitUs: Long, onPulse: Boolean = false) {
        val codec = decoder ?: return
        var timeout = waitUs
        repeat(16) {
            // Gate before dequeue, never hold a vendor output buffer until vsync.
            // The first picture, a blocked OMX input, or severe ingress backlog
            // always bypasses this gate. A missing display clock falls back to polling.
            val pressure = smooth && underPressure()
            if (smooth && waitUs == 0L && lastReleaseAt != 0L && pending.get() - pacer.depth < 14) {
                val now = SystemClock.uptimeMillis()
                if (!onPulse && !pressure && pulse.recent(now)) return
                val gap = if (pressure) 10L else 12L
                if (now - lastReleaseAt < gap) return
            }
            health.step("codec.dequeue-output")
            val i = codec.dequeueOutputBuffer(info, timeout)
            health.step("streaming")
            timeout = 0
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                health.step("codec.format")
                val f = codec.outputFormat
                fun span(axis: String, start: String, end: String): Int =
                    if (f.containsKey(start) && f.containsKey(end)) f.getInteger(end) - f.getInteger(start) + 1
                    else f.getInteger(axis)
                outWidth = span(MediaFormat.KEY_WIDTH, "crop-left", "crop-right").coerceAtLeast(1)
                outHeight = span(MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom").coerceAtLeast(1)
                ReceiverLog.event("codec.format id=$run size=${outWidth}x$outHeight")
                stats(run, outWidth, outHeight, 0, false)
            }
            if (i >= 0) {
                val picture = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                if (picture) {
                    if (++instanceOutputs == 1) {
                        ReceiverLog.event("codec.first-picture id=$run instance=$instance size=${outWidth}x$outHeight " +
                            "afterMs=${SystemClock.uptimeMillis() - instanceStart} queued=$instanceInputs syncs=$instanceSyncs")
                    }
                    val pts = info.presentationTimeUs
                    if (pts in 0L..previousUs && pts > lastOutputUs) {
                        lastOutputUs = pts
                        val span = previousUs - pts
                        if (span <= 1_000_000L) maxLeadUs = maxOf(maxLeadUs, span)
                    }
                    withoutOutput = 0
                    wantRescue = false
                }
                val backlog = pending.get() - pacer.depth
                val before = SystemClock.uptimeMillis()
                val paint = if (smooth) backlog < 14 || before - lastReleaseAt >= 10
                            else backlog < 5 || before - lastPaint >= 24
                val render = target?.isValid == true && picture && paint
                if (picture) health.picture(render)
                health.step("codec.release-output")
                codec.releaseOutputBuffer(i, render)
                health.step("streaming")
                val after = SystemClock.uptimeMillis()
                maxReleaseMs = maxOf(maxReleaseMs, after - before)
                if (render) {
                    if (lastPaint != 0L && after - lastPaint >= 65) outputGaps++
                    if (pressure && !onPulse) pressurePaints++
                    // Time the gap from the start of release. Surface blocking already
                    // consumes part of the display interval on synchronous OMX devices.
                    lastReleaseAt = before
                    rendered()
                    if (smooth && after - lastNotice >= 5000) {
                        ReceiverLog.event("codec.timing id=$run instance=$instance " + timing())
                        lastNotice = after
                    }
                    // Retry the blocked input after one picture, even if several are ready.
                    if (smooth && (waitUs > 0L || backlog < 14)) return
                }
            }
        }
    }
    private fun failed(error: Exception) {
        val id = run
        ReceiverLog.problem("codec.error id=$id", error)
        run = 0
        release()
        gate.beginTeardown()
        health.end()
        failure(id, error.javaClass.simpleName)
    }
    fun end(id: Long) {
        handler.post {
            if (id != run) return@post
            run = 0
            release()
            gate.beginTeardown()
            health.end()
        }
    }
    private fun release(keepQueue: Boolean = false) {
        handler.removeCallbacks(drain)
        val pacing = if (decoder != null) timing() else ""
        pulse.stop()
        if (!keepQueue) pacer.clear()
        history.clear()
        withoutOutput = 0
        wantRescue = false
        firstTimestamp = Long.MIN_VALUE
        previousUs = -1L
        if (software != 0L) {
            health.step("codec.software-close")
            ReceiverLog.event("software.released calls=$softwareCalls totalMs=$softwareMs " +
                "maxMs=$longestSoftwareMs paintLimited=$softwareLimited")
            SoftwareVideo.close(software)
            software = 0
        }
        val codec = decoder
        decoder = null
        inputs = null
        health.codec(false)
        if (codec != null) {
            val before = SystemClock.uptimeMillis()
            health.step("codec.stop")
            runCatching { codec.stop() }.onFailure { ReceiverLog.problem("codec.stop.error", it) }
            health.step("codec.release")
            runCatching { codec.release() }.onFailure { ReceiverLog.problem("codec.release.error", it) }
            ReceiverLog.event("codec.released instance=$instance durationMs=${SystemClock.uptimeMillis() - before} " +
                "inputs=$instanceInputs syncs=$instanceSyncs pictures=$instanceOutputs " +
                "inputWaitMs=$inputWaitMs longestInputWaitMs=$maxInputWaitMs $pacing")
        }
        health.step("await-keyframe")
    }
    fun close() {
        closing = true
        handler.post { release(); target = null; gate.beginTeardown(); health.end(); thread.quit() }
    }
}
