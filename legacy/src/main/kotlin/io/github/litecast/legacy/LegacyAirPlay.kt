/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.graphics.BitmapFactory
import android.view.Surface
import io.github.jqssun.airplay.audio.DacpController
import io.github.jqssun.airplay.audio.DmapParser
import io.github.jqssun.airplay.audio.TrackInfo
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge as Bridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.UsbMdnsAdvertiser
import java.io.File
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.pow

/** Serialize native handles across network changes. No JNI callback waits on the main thread. */
internal class LegacyAirPlay(private val owner: ReceiverService, private val link: Link) :
    RaopCallbackHandler, LogListener {
    companion object { private val native = Executors.newSingleThreadExecutor { Thread(it, "LiteCast-AirPlay") } }
    @Volatile private var closed = false
    @Volatile private var mirrorId = 0L
    @Volatile private var videoId = 0L
    @Volatile private var volume = 0f
    private var audioId = 0L
    // Matches the native packed AudioDebugData. Read on the serialized JNI worker,
    // including the last counters before teardown for short bursts.
    private val audioStats = java.nio.ByteBuffer.allocateDirect(64).order(java.nio.ByteOrder.nativeOrder())
    private fun noteAudio(h: Long, stage: String) {
        val b = audioStats
        if (!Bridge.nativeServerAudioDebug(h, b)) return
        ReceiverLog.event("audio.$stage queueMs=${b.getShort(0).toInt() and 65535} " +
            "targetMs=${b.getShort(2).toInt() and 65535} trims=${b.getInt(4)} " +
            "drops=${b.getInt(8)} fills=${b.getInt(12)} underruns=${b.getInt(16)} " +
            "decodeUs=${b.getInt(20)}/${b.getInt(24)} xrun=${b.getInt(30)} errors=${b.getInt(34)}")
    }
    private val audioPoll = object : Runnable {
        override fun run() {
            if (closed || audioId == 0L) return
            useHandle { noteAudio(it, "sample") }
            owner.main.postDelayed(this, 1500)
        }
    }
    private var dacp: DacpController? = null
    private var pending: TrackInfo? = null
    private var pendingArt: android.graphics.Bitmap? = null
    private var handle = 0L
    private var mdns: UsbMdnsAdvertiser? = null
    private val profile = VideoProfile.read(owner.prefs)
    private val decoder = MirrorDecoder(profile, owner.prefs.getBoolean("software_first", false),
        owner.prefs.getBoolean("smooth_video", true), { id, width, height, fps, software ->
        ui {
            if (mirrorId == id && owner.mode == Mode.MIRROR) {
                owner.videoSize = "${width}×${height}"
                owner.videoAspect = width.toFloat() / height
                owner.frameStamp = android.os.SystemClock.elapsedRealtime()
                owner.softwareVideo = software
                owner.outputFps = fps
                owner.redraw()
            }
        }
    }) { id, reason ->
        ui {
            if (mirrorId == id) {
                owner.endSession()
                owner.message = "镜像解码失败 · $reason，请在画质设置中选择较低档位"
                owner.redraw()
            }
        }
    }
    private fun ui(action: () -> Unit) {
        owner.main.post { if (!closed) action() }
    }
    private fun useHandle(action: (Long) -> Unit) {
        native.execute { if (!closed && handle != 0L) action(handle) }
    }
    private fun deviceId(): ByteArray {
        val saved = owner.prefs.getString("mac", null)
        if (saved != null && saved.matches(Regex("[0-9a-f]{12}")))
            return ByteArray(6) { saved.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val result = ByteArray(6)
        SecureRandom().nextBytes(result)
        result[0] = ((result[0].toInt() and 0xf0) or 0x0a).toByte()
        owner.prefs.edit().putString("mac", result.joinToString("") { "%02x".format(Locale.US, it) }).apply()
        return result
    }
    fun start() {
        native.execute {
            if (closed) return@execute
            try {
                ReceiverLog.event("air.init size=${profile.width}x${profile.height} fps=${profile.fps}")
                // Older Android linkers may not resolve dependent libraries from the APK directory.
                System.loadLibrary("c++_shared")
                System.loadLibrary("oboe")
                Bridge.ensureLoaded()
                ReceiverLog.nativePath()?.let(Bridge::nativeSetDiagnosticPath)
                ReceiverLog.event("air.library.ready")
                Bridge.nativeSetDefaultStreamValues(44100, 512)
                val name = owner.name
                val path = File(owner.filesDir, "receiver.key").absolutePath
                val h = Bridge.nativeInit(this, deviceId(), name, path, false, owner.prefs.getBoolean("pin", false))
                check(h != 0L) { "AirPlay initialization failed" }
                handle = h
                // Leave enough time for old TV audio mixers to survive a display reconfiguration.
                Bridge.nativeServerAudioConfigure(h, 120, 95, 2048, true, true, false, false, false)
                Bridge.nativeSetH265Enabled(h, false)
                Bridge.nativeSetCodecs(h, true, true)
                Bridge.nativeSetHlsEnabled(h, true)
                Bridge.nativeSetLang(h, "zh-CN:en")
                Bridge.nativeSetFeature(h, Bridge.FT_MIRROR, true)
                Bridge.nativeSetFeature(h, Bridge.FT_AUDIO, true)
                Bridge.nativeSetPlist(h, "maxFPS", profile.fps)
                Bridge.nativeSetDisplaySize(h, profile.width, profile.height, profile.fps)
                val port = Bridge.nativeStart(h, 7000).takeIf { it > 0 } ?: Bridge.nativeStart(h, 0)
                check(port > 0) { "No port" }
                ReceiverLog.event("air.server.ready")
                val services = listOf(
                    MdnsService(checkNotNull(Bridge.nativeGetRaopServiceName(h)), "_raop._tcp", port,
                        checkNotNull(Bridge.nativeGetRaopTxtRecords(h))),
                    MdnsService(Bridge.nativeGetServerName(h) ?: name, "_airplay._tcp", port,
                        checkNotNull(Bridge.nativeGetAirplayTxtRecords(h)))
                )
                if (closed) return@execute
                mdns = UsbMdnsAdvertiser(services, link.name) { _, ip ->
                    if (!closed) {
                        ReceiverLog.event("air.discovery ready=${ip != null}")
                        owner.airReady = ip != null
                        owner.airState = if (ip != null) "已就绪" else "等待组播网络"
                        owner.redraw()
                    }
                }.also { it.start() }
                ui { if (!owner.airReady) owner.airState = "正在广播"; owner.redraw() }
            } catch (error: Throwable) {
                ReceiverLog.problem("air.init.failed", error)
                destroy()
                android.util.Log.e("LiteCast", "AirPlay initialization", error)
                ui {
                    owner.airState = if (error is LinkageError) "原生库不可用 · 需要 ARMv7" else "启动失败 · 请重新连接"
                    owner.airReady = false
                    owner.redraw()
                }
            }
        }
    }

    private fun destroy() {
        runCatching { mdns?.stop() }
        mdns = null
        val h = handle
        handle = 0
        if (h != 0L) {
            runCatching { Bridge.nativeStop(h) }
            runCatching { Bridge.nativeDestroy(h) }
        }
    }
    fun close() {
        ReceiverLog.event("air.close")
        closed = true
        owner.main.removeCallbacks(audioPoll)
        dacp?.release()
        decoder.close()
        native.execute { destroy() }
    }
    fun surface(value: Surface?) = decoder.surface(value)
    fun disconnect() {
        ReceiverLog.event("air.disconnect mirror=$mirrorId video=$videoId")
        decoder.end(mirrorId)
        mirrorId = 0
        videoId = 0
        audioId = 0
        pending = null
        pendingArt = null
        owner.main.removeCallbacks(audioPoll)
        useHandle { Bridge.nativeServerAudioStop(it); Bridge.nativeDisconnectClients(it) }
    }
    fun report(id: Long, pos: Long, duration: Long, rate: Float, ready: Boolean) {
        if (id == 0L) return
        if (duration < 0 && videoId == id) videoId = 0
        useHandle { Bridge.nativeUpdatePlaybackInfo(it, pos / 1000f,
            if (duration < 0) -1f else duration / 1000f, rate, ready, id) }
    }

    override fun onMirrorRunning(running: Boolean, runId: Long) {
        if (closed) return
        ReceiverLog.event("air.mirror running=$running id=$runId previous=$mirrorId video=$videoId")
        if (!running) {
            if (runId != mirrorId) return
            decoder.end(runId)
            ui { if (runId == mirrorId) { mirrorId = 0; owner.airEnd(Mode.MIRROR) } }
            return
        }
        if (runId <= mirrorId || runId <= videoId) return
        mirrorId = runId
        videoId = 0
        decoder.begin(runId)
        ui { if (runId == mirrorId) owner.airStream(Mode.MIRROR) }
    }
    override fun onMirrorError(runId: Long, reason: Int) {
        ReceiverLog.event("air.mirror.error id=$runId reason=$reason")
        onMirrorRunning(false, runId)
    }
    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean, runId: Long) {
        if (!closed && !isH265 && runId == mirrorId && runId != 0L) decoder.data(runId, data, ntpTimeNs)
    }
    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float, runId: Long) {
        if (closed || runId != mirrorId || w !in 16f..4096f || h !in 16f..4096f) return
        ReceiverLog.event("air.size id=$runId source=${srcW}x$srcH stream=${w}x$h")
        decoder.size(runId, w.toInt(), h.toInt())
        ui { if (runId == mirrorId) { owner.videoAspect = w / h; owner.videoSize = ""; owner.redraw() } }
    }
    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean, audioId: Long) {
        ReceiverLog.event("audio.format id=$audioId ct=$ct spf=$spf screen=$usingScreen mirror=$mirrorId")
        ui {
            this.audioId = audioId
            owner.pin = ""
            owner.main.removeCallbacks(audioPoll)
            owner.main.postDelayed(audioPoll, 500)
        }
        useHandle {
            Bridge.nativeServerAudioFormat(it, ct, spf)
            val ok = Bridge.nativeServerAudioStart(it)
            ReceiverLog.event("audio.start id=$audioId ok=$ok")
        }
    }
    override fun onAudioDataStarted(audioId: Long) = ui {
        ReceiverLog.event("audio.data id=$audioId mirror=$mirrorId video=$videoId")
        if (this.audioId == audioId && mirrorId == 0L && videoId == 0L) {
            owner.airStream(Mode.MUSIC)
            pending?.let(owner::track)
            owner.cover = pendingArt
            owner.redraw()
        }
    }
    override fun onAudioTeardown() {
        ReceiverLog.event("audio.teardown mirror=$mirrorId video=$videoId")
        useHandle { noteAudio(it, "stop"); Bridge.nativeServerAudioStop(it) }
        ui { owner.main.removeCallbacks(audioPoll); audioId = 0; pending = null; pendingArt = null; owner.airEnd(Mode.MUSIC) }
    }
    override fun onClientVolume(db: Float) {
        if (!db.isFinite()) return
        volume = db.coerceIn(-144f, 0f)
        val gain = if (volume < -30f) 0f else 10f.pow(volume / 20f)
        useHandle { Bridge.nativeServerAudioSetClientGain(it, gain) }
    }
    override fun onClientVolumeQuery() = volume
    override fun onMetadata(data: ByteArray) {
        if (data.size > 1024 * 1024) return
        val track = runCatching { TrackInfo.fromDmap(DmapParser.parse(data)) }.getOrNull() ?: return
        ui { pending = track; owner.track(track) }
    }
    override fun onCoverArt(data: ByteArray) {
        if (data.isEmpty()) {
            ui { pendingArt = null; if (owner.mode == Mode.MUSIC) { owner.cover = null; owner.redraw() } }
            return
        }
        if (data.size > 4 * 1024 * 1024) return
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        if (opts.outWidth !in 1..8192 || opts.outHeight !in 1..8192) return
        opts.inJustDecodeBounds = false
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 512)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        val art = BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        ui { pendingArt = art; if (owner.mode == Mode.MUSIC) { owner.cover = art; owner.redraw() } }
    }
    override fun onProgress(start: Long, curr: Long, end: Long) = ui {
        if (owner.mode == Mode.MUSIC && end > start) {
            owner.musicMs = (curr - start).coerceAtLeast(0) * 1000 / 44100
            owner.musicTotal = (end - start) * 1000 / 44100
            owner.redraw()
        }
    }
    override fun onDisplayPin(pin: String) = ui { owner.pin = pin; owner.foreground() }
    override fun onVideoPreparing(playId: Long) {
        ReceiverLog.event("air.url.prepare id=$playId mirror=$mirrorId")
        if (playId > videoId && playId > mirrorId) videoId = playId
    }
    override fun onVideoPlay(location: String, startPositionSeconds: Float, playId: Long) {
        ReceiverLog.event("air.url.play id=$playId mirror=$mirrorId")
        if (playId < videoId || playId <= mirrorId) return
        val target = runCatching { URI(location) }.getOrNull()
        if (target == null || target.scheme?.lowercase() !in listOf("http", "https") ||
            target.host.isNullOrBlank() || target.userInfo != null) {
            report(playId, 0, -1, 0f, false)
            return
        }
        videoId = playId
        if (mirrorId != 0L) { decoder.end(mirrorId); mirrorId = 0 }
        ui { if (playId == videoId) owner.airVideo(location, startPositionSeconds, playId) }
    }
    override fun onVideoScrub(positionSeconds: Float) = ui { owner.airSeek((positionSeconds * 1000).toLong()) }
    override fun onVideoRate(rate: Float) = ui { if (rate.isFinite()) owner.airRate(rate) }
    override fun onVideoStop(playId: Long) = ui {
        ReceiverLog.event("air.url.stop id=$playId")
        if (playId == videoId) { videoId = 0; owner.airEnd(Mode.VIDEO, playId) }
    }
    override fun onVideoSessionPoll() = Unit
    override fun onSenderReplaced() = ui { owner.pin = "" }
    override fun onConnectionInit() = ReceiverLog.event("air.connection.open")
    override fun onConnectionDestroy() = ReceiverLog.event("air.connection.close")
    override fun onConnectionReset(reason: Int) = ReceiverLog.event("air.connection.reset reason=$reason")
    override fun onDacpId(dacpId: String, activeRemote: String) = ui {
        val control = dacp ?: runCatching { DacpController(owner) }.getOrNull()?.also { dacp = it }
        control?.update(dacpId, activeRemote)
    }
    fun remote(action: String): Boolean {
        val control = dacp
        if (control?.ready != true) {
            android.widget.Toast.makeText(owner, "发送端暂未提供遥控，请在手机上操作", android.widget.Toast.LENGTH_SHORT).show()
            return false
        }
        when (action) {
            "play" -> control.play()
            "pause" -> control.pause()
            "next" -> control.nextItem()
            "prev" -> control.prevItem()
        }
        return true
    }
    override fun onLog(msg: String) = Unit
}
