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
    private val stats: (Long, Int, Int, Int) -> Unit,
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
    private val gate = MirrorFrameGate(frameLimit)
    private var run = 0L
    private var target: Surface? = null
    private var width = profile.width
    private var height = profile.height
    private var decoder: MediaCodec? = null
    private var inputs: Array<ByteBuffer>? = null
    private val info = MediaCodec.BufferInfo()
    private val drain = object : Runnable {
        override fun run() {
            if (decoder == null) return
            try { output(0) } catch (e: Exception) { failed(e); return }
            handler.postDelayed(this, if (profile.fps == 60) 5L else 10L)
        }
    }

    fun begin(id: Long) {
        handler.post {
            release()
            run = id
            width = profile.width
            height = profile.height
            gate.armGate()
        }
    }
    fun size(id: Long, w: Int, h: Int) {
        if (w !in 16..4096 || h !in 16..4096) return
        handler.post {
            if (run != id || width == w && height == h) return@post
            width = w
            height = h
            if (decoder != null) { release(); gate.armGate() }
        }
    }
    fun surface(surface: Surface?) {
        handler.post {
            if (surface === target && surface?.isValid == true) return@post
            if (decoder != null) { release(); gate.armGate() }
            target = surface
            startIfReady()
        }
    }
    fun data(id: Long, bytes: ByteArray, pts: Long) {
        if (bytes.isEmpty() || bytes.size > frameLimit) return
        // Limit both the latency and heap cost of pending JNI callbacks on 32-bit devices.
        if (pendingBytes.addAndGet(bytes.size) > frameLimit * 2) {
            pendingBytes.addAndGet(-bytes.size)
            return
        }
        if (pending.incrementAndGet() > 16) {
            pending.decrementAndGet()
            pendingBytes.addAndGet(-bytes.size)
            return
        }
        if (!handler.post {
            try {
                if (id != run || run == 0L) return@post
                if (!gate.offer(bytes, pts, false)) startIfReady()
                else submit(bytes, pts)
            } catch (e: Exception) { failed(e) }
            finally { pending.decrementAndGet(); pendingBytes.addAndGet(-bytes.size) }
        }) {
            pending.decrementAndGet()
            pendingBytes.addAndGet(-bytes.size)
        }
    }
    private fun startIfReady() {
        val surface = target ?: return
        if (!surface.isValid || run == 0L || decoder != null || gate.peekFirstKeyframeH265() == null) return
        try {
            // Some early OMX implementations reject optional MediaFormat hints. A retry
            // without them preserves the actual H.264 stream dimensions and timestamps.
            fun open(withHints: Boolean): MediaCodec {
                val format = MediaFormat.createVideoFormat("video/avc", width, height)
                if (withHints) {
                    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,
                        (width * height * 3 / 4).coerceIn(1024 * 1024, frameLimit))
                    format.setInteger(MediaFormat.KEY_FRAME_RATE, profile.fps)
                }
                val codec = MediaCodec.createDecoderByType("video/avc")
                decoder = codec
                codec.configure(format, surface, null, 0)
                codec.start()
                return codec
            }
            outWidth = width
            outHeight = height
            frameCount = 0
            since = SystemClock.elapsedRealtime()
            val codec = try { open(true) } catch (_: Exception) {
                release()
                if (!surface.isValid) return
                open(false)
            }
            inputs = codec.inputBuffers
            for (frame in gate.openAndDrain()) submit(frame.data, frame.ptsNs)
            handler.post(drain)
        } catch (e: Exception) {
            if (surface.isValid) failed(e) else { release(); gate.armGate() }
        }
    }
    private fun submit(bytes: ByteArray, pts: Long) {
        val codec = decoder ?: return
        var idx = codec.dequeueInputBuffer(0)
        for (i in 0..5) {
            if (idx >= 0) break
            output(4000)
            idx = codec.dequeueInputBuffer(4000)
        }
        if (idx < 0) return
        val input = requireNotNull(inputs)[idx]
        input.clear()
        check(input.remaining() >= bytes.size) { "Frame too large" }
        input.put(bytes)
        codec.queueInputBuffer(idx, 0, bytes.size, pts / 1000, 0)
        output(0)
    }
    private fun output(waitUs: Long) {
        val codec = decoder ?: return
        var timeout = waitUs
        repeat(16) {
            val i = codec.dequeueOutputBuffer(info, timeout)
            timeout = 0
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                fun span(axis: String, start: String, end: String): Int =
                    if (f.containsKey(start) && f.containsKey(end)) f.getInteger(end) - f.getInteger(start) + 1
                    else f.getInteger(axis)
                outWidth = span(MediaFormat.KEY_WIDTH, "crop-left", "crop-right").coerceAtLeast(1)
                outHeight = span(MediaFormat.KEY_HEIGHT, "crop-top", "crop-bottom").coerceAtLeast(1)
                stats(run, outWidth, outHeight, 0)
            }
            if (i >= 0) {
                val render = target?.isValid == true && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                codec.releaseOutputBuffer(i, render)
                if (render) {
                    ++frameCount
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - since
                    if (elapsed >= 1000) {
                        // Frames delivered to Surface, not a measurement of panel refresh.
                        stats(run, outWidth, outHeight, ((frameCount * 1000L + elapsed / 2) / elapsed).toInt())
                        frameCount = 0
                        since = now
                    }
                }
            }
        }
    }
    private fun failed(error: Exception) {
        val id = run
        run = 0
        release()
        gate.beginTeardown()
        failure(id, error.javaClass.simpleName)
    }
    fun end(id: Long) {
        handler.post {
            if (id != run) return@post
            run = 0
            release()
            gate.beginTeardown()
        }
    }
    private fun release() {
        handler.removeCallbacks(drain)
        val codec = decoder
        decoder = null
        inputs = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
    }
    fun close() {
        handler.post { release(); target = null; gate.beginTeardown(); thread.quit() }
    }
}
