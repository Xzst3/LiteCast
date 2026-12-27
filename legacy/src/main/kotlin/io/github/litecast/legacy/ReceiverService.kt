/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.app.*
import android.content.*
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.*
import android.util.Log
import android.view.SurfaceView
import androidx.media3.common.*
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.litecast.dlna.*
import io.github.litecast.net.LanProxyBypass
import io.github.jqssun.airplay.audio.TrackInfo

@android.annotation.TargetApi(26)
private object OreoService {
    fun start(context: Context, intent: Intent) { context.startForegroundService(intent) }
    fun notification(context: Context): Notification.Builder {
        val channel = NotificationChannel("receiver", "投屏服务", NotificationManager.IMPORTANCE_LOW)
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        return Notification.Builder(context, "receiver")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        if (context.getSharedPreferences("receiver", 0).getBoolean("boot", true)) ReceiverService.start(context)
    }
}

internal enum class Mode { IDLE, DLNA, VIDEO, MIRROR, MUSIC }

internal class ReceiverService : Service(), AvTransport.Host {
    companion object {
        fun start(context: Context) {
            val intent = Intent(context, ReceiverService::class.java)
            if (Build.VERSION.SDK_INT >= 26) OreoService.start(context, intent)
            else context.startService(intent)
        }
    }
    inner class LocalBinder : Binder() { val service get() = this@ReceiverService }
    override fun onBind(intent: Intent) = LocalBinder()
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    val main = Handler(Looper.getMainLooper())
    val prefs by lazy { getSharedPreferences("receiver", 0) }
    private lateinit var endpoint: ReceiverEndpoint
    private val av get() = endpoint.transport
    val name get() = endpoint.name
    var screen: ReceiverActivity? = null
    var mode = Mode.IDLE
        private set
    var address = ""
    var dlnaState = "正在启动"
    var airState = "等待网络"
    var dlnaReady = false
    var airReady = false
    var title = ""
    var artist = ""
    var message = ""
    var pin = ""
    var videoAspect = 16f / 9
    var videoSize = ""
    var softwareVideo = false
    var outputFps = 0
    var frameStamp = 0L
    var subtitle = ""
    val videoInfo: String get() {
        if (videoSize.isEmpty()) return ""
        if (mode == Mode.MIRROR) {
            val decoder = if (softwareVideo) "FFmpeg 软解" else "系统解码"
            return if (outputFps > 0 && SystemClock.elapsedRealtime() - frameStamp < 2200)
                "$videoSize  ·  $decoder  ·  $outputFps fps" else "$videoSize  ·  $decoder"
        }
        val rate = player?.videoFormat?.frameRate ?: -1f
        return if (rate.isFinite() && rate > 0) "$videoSize  ·  片源 ${(rate + 0.5f).toInt()} fps" else videoSize
    }
    var cover: android.graphics.Bitmap? = null
    private val music by lazy { MusicExtras(this) { cover = it; redraw() } }
    var musicPaused = false
    private var musicStamp = 0L
    var musicMs = 0L
        set(value) { field = value; musicStamp = SystemClock.elapsedRealtime() }
    var musicTotal = 0L
    var isAudio = false
    private var load = -1L
    private var airId = 0L
    private var player: ExoPlayer? = null
    private val inspector = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var probe: java.util.concurrent.Future<*>? = null
    private var retry: Runnable? = null
    private var output: SurfaceView? = null
    private var stopped = false
    private var air: LegacyAirPlay? = null
    private var activeLink: Link? = null
    private var mirrorWifi: WifiManager.WifiLock? = null
    val position: Long get() {
        player?.let { return it.currentPosition.coerceAtLeast(0) }
        if (mode != Mode.MUSIC || musicPaused || musicStamp == 0L) return musicMs
        val progress = (musicMs + SystemClock.elapsedRealtime() - musicStamp).coerceAtLeast(0)
        return if (musicTotal > 0) minOf(progress, musicTotal) else progress
    }
    val lyricLines get() = music.lines
    val audioAdvancing get() = player?.isPlaying ?: (mode == Mode.MUSIC && !musicPaused)
    val audioSeekable get() = player?.isCurrentMediaItemSeekable == true
    val audioLive get() = player?.isCurrentMediaItemLive == true
    val duration get() = player?.duration?.coerceAtLeast(0) ?: musicTotal
    val playing get() = player?.playWhenReady ?: (mode == Mode.MUSIC && !musicPaused)
    private val connectivity = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            main.removeCallbacks(reconnect)
            main.postDelayed(reconnect, 800)
        }
    }
    private val reconnect = Runnable { if (!stopped) endpoint.refresh() }

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        ReceiverLog.event("service.create")
        runCatching { JellyBeanTls.install() }.onFailure { ReceiverLog.problem("tls.init", it) }
        val launch = PendingIntent.getActivity(this, 0, Intent(this, ReceiverActivity::class.java),
            if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val builder = if (Build.VERSION.SDK_INT >= 26) OreoService.notification(this) else Notification.Builder(this)
        startForeground(16, builder.setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("轻投 · 兼容版").setContentText("正在等待投屏").setOngoing(true)
            .setContentIntent(launch).build())
        endpoint = ReceiverEndpoint(this, this, { link, info, ok ->
            ReceiverLog.event("network.changed connected=${link != null} dlna=$ok")
            address = link?.ip?.hostAddress.orEmpty()
            dlnaReady = ok
            dlnaState = info
            if (link != activeLink || (air == null && link != null)) {
                if (mode != Mode.IDLE && mode != Mode.DLNA) endSession(false)
                activeLink = link
                restartAir()
            }
            redraw()
        }, {
            if (mode == Mode.DLNA && av.active && av.currentLoadId() == load) {
                title = av.title.ifBlank { title }
                artist = av.trackMetadata.artist
                if (isAudio) refreshTrack()
                redraw()
            }
        })
        registerReceiver(connectivity, IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION))
        endpoint.refresh()
        ReceiverLog.event("service.ready")
    }

    fun profile(): VideoProfile = VideoProfile.read(prefs)
    fun selectProfile(next: VideoProfile) {
        if (next == profile() || mode != Mode.IDLE) return
        ReceiverLog.event("profile.changed height=${next.height} fps=${next.fps}")
        next.save(prefs)
        restartAir()
    }

    fun restart() {
        if (mode != Mode.IDLE) endSession()
        restartAir()
        endpoint.refresh()
    }

    private fun restartAir() {
        air?.close()
        air = null
        pin = ""
        airReady = false
        val link = activeLink
        airState = if (link == null) "等待网络" else "正在启动"
        if (link != null) {
            val session = LegacyAirPlay(this, link)
            air = session
            session.start()
        }
        redraw()
    }

    fun redraw() { screen?.render() }
    fun foreground() {
        if (screen == null) runCatching {
            startActivity(Intent(this, ReceiverActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("cast", true))
        }.onFailure { Log.w("LiteCast", "Open the receiver manually", it) }
        redraw()
    }

    fun attach(view: SurfaceView?) {
        ReceiverLog.event("surface.attach visible=${view != null} mode=$mode")
        output = view
        player?.setVideoSurfaceView(view)
        air?.surface(if (mode == Mode.MIRROR) view?.holder?.surface else null)
    }

    private fun command(task: () -> Unit) {
        val token = av.currentLoadId()
        main.post { if (!stopped && token == load && mode == Mode.DLNA) task() }
    }
    override fun dlnaLoad(uri: String, title: String, mime: String, autoPlay: Boolean) {
        val token = av.currentLoadId()
        main.post {
            if (stopped || token != av.currentLoadId() || !av.active) return@post
            if (mode != Mode.IDLE && mode != Mode.DLNA) air?.disconnect()
            resetPlayer()
            ReceiverLog.event("dlna.load id=$token autoPlay=$autoPlay")
            load = token
            mode = Mode.DLNA
            artist = av.trackMetadata.artist
            this.title = title.ifBlank { "DLNA 播放" }
            startUrl(uri, mime, autoPlay, 0)
        }
    }
    override fun dlnaSetPlaying(playing: Boolean) = command { player?.playWhenReady = playing }
    override fun dlnaSeek(positionMs: Long) = command { player?.seekTo(positionMs) }
    override fun dlnaSetSpeed(speed: Float) = command { player?.setPlaybackSpeed(speed) }
    override fun dlnaStop() = command { endSession() }

    fun airVideo(url: String, seconds: Float, id: Long) {
        if (mode == Mode.DLNA) av.onInactive(load)
        resetPlayer()
        mode = Mode.VIDEO
        title = "AirPlay 视频"
        airId = id
        startUrl(url, MediaProbe.extensionMime(url), true, (seconds * 1000).toLong().coerceAtLeast(0))
    }
    fun airRate(rate: Float) {
        if (mode != Mode.VIDEO) return
        player?.playWhenReady = rate > 0
        if (rate > 0) player?.setPlaybackSpeed(rate.coerceIn(0.25f, 4f))
    }
    fun airSeek(ms: Long) { if (mode == Mode.VIDEO) player?.seekTo(ms.coerceAtLeast(0)) }
    fun airEnd(expected: Mode, id: Long = 0) {
        if (mode == expected && (id == 0L || id == airId)) endSession(false)
    }
    fun airStream(next: Mode) {
        pin = ""
        ReceiverLog.event("session.transition from=$mode to=$next")
        if (mode == next) return
        if (mode == Mode.DLNA) av.onInactive(load)
        resetPlayer()
        mode = next
        title = if (next == Mode.MUSIC) "AirPlay 音乐" else "屏幕镜像"
        if (next == Mode.MIRROR) {
            air?.surface(output?.holder?.surface)
            keepMirrorWifiActive()
        }
        foreground()
    }

    // Multicast discovery and streaming use different locks. Request high
    // performance only while mirroring on Wi-Fi, never for Ethernet or standby.
    @Suppress("DEPRECATION")
    private fun keepMirrorWifiActive() {
        val link = activeLink ?: return
        if (mirrorWifi != null || !link.name.matches(Regex("(wlan|wifi|ra|tiwlan)[a-zA-Z0-9_.-]*"))) return
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LiteCast:mirror")
            lock.setReferenceCounted(false)
            lock.acquire()
            mirrorWifi = lock
            ReceiverLog.event("mirror.wifi highPerf=${lock.isHeld}")
        } catch (e: RuntimeException) {
            ReceiverLog.event("mirror.wifi unavailable=${e.javaClass.simpleName}")
        }
    }
    fun track(data: TrackInfo) {
        if (mode != Mode.MUSIC) return
        val next = data.title.ifBlank { "AirPlay 音乐" }
        val changed = artist != data.artist || title != next
        if (changed) musicMs = 0
        title = next
        artist = data.artist
        // Some senders only include duration on the initial DMAP message.
        if (changed || data.durationMs > 0L) musicTotal = data.durationMs.coerceAtLeast(0)
        music.select(data.title, artist, data.album, musicTotal)
        redraw()
    }

    private fun refreshTrack() {
        val p = player ?: return
        if (!isAudio) return
        val meta = p.mediaMetadata
        val dlna = if (mode == Mode.DLNA) av.trackMetadata else null
        val track = dlna?.title?.takeIf { it.isNotBlank() } ?: meta.title?.toString().orEmpty()
        if (track.isNotBlank()) title = track
        artist = dlna?.artist?.takeIf { it.isNotBlank() } ?: meta.artist?.toString().orEmpty()
        val album = dlna?.album?.takeIf { it.isNotBlank() } ?: meta.albumTitle?.toString().orEmpty()
        music.select(track, artist, album, duration)
        val uri = p.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        music.cover(uri, dlna?.albumArtUri.orEmpty(), meta.artworkData)
    }

    private fun startUrl(uri: String, mime: String, play: Boolean, start: Long) {
        pin = ""
        ReceiverLog.event("player.start mode=$mode startMs=$start play=$play hls=${mime == MediaProbe.HLS} dash=${mime == MediaProbe.DASH}")
        message = "正在载入"
        foreground()
        try {
            LanProxyBypass.install()
            val data = DefaultHttpDataSource.Factory().setUserAgent(MediaProbe.USER_AGENT)
                .setConnectTimeoutMs(12000).setReadTimeoutMs(18000)
            val profile = profile()
            val buffers = DefaultLoadControl.Builder()
                .setBufferDurationsMs(5000, 15000, 1200, 2500)
                .setTargetBufferBytes(if (profile.height > 1080) 24 * 1024 * 1024 else 16 * 1024 * 1024).build()
            val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
                .setLoadControl(buffers).setMediaSourceFactory(DefaultMediaSourceFactory(data)).build()
            player = p
            // Avoid the 720p logical framebuffer of many Android TVs capping an HD stream.
            // An adaptive rendition still needs a supported decoder and adequate bandwidth.
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setViewportSize(profile.width, profile.height, true)
                .setMaxVideoFrameRate(profile.fps).build()
            p.setVideoSurfaceView(output)
            p.setAudioAttributes(AudioAttributes.DEFAULT, true)
            var inspected = false
            var retries = 0
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (p !== player || state == Player.STATE_IDLE && p.playerError != null) return
                    ReceiverLog.event("player.state mode=$mode state=$state posMs=$position playing=${p.playWhenReady}")
                    if (state == Player.STATE_ENDED) { endSession(false); return }
                    if (state == Player.STATE_READY) refreshTrack()
                    message = if (state == Player.STATE_BUFFERING) "正在缓冲" else ""
                    update()
                }
                override fun onTracksChanged(tracks: Tracks) {
                    if (p !== player) return
                    ReceiverLog.event("player.tracks groups=${tracks.groups.size} mode=$mode")
                    isAudio = !tracks.containsType(C.TRACK_TYPE_VIDEO) && tracks.containsType(C.TRACK_TYPE_AUDIO)
                    if (isAudio) refreshTrack() else { music.clear(); cover = null }
                    redraw()
                }
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    if (p === player && isAudio) { refreshTrack(); redraw() }
                }
                override fun onVideoSizeChanged(size: VideoSize) {
                    if (p === player && size.width > 0 && size.height > 0) {
                        ReceiverLog.event("player.size w=${size.width} h=${size.height}")
                        videoSize = "${size.width}×${size.height}"
                        videoAspect = size.width * size.pixelWidthHeightRatio / size.height
                        redraw()
                    }
                }
                override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                    if (p !== player) return
                    subtitle = cueGroup.cues.mapNotNull { it.text }.joinToString("\n")
                    redraw()
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (p !== player) return
                    ReceiverLog.problem("player.error mode=$mode code=${error.errorCode}", error)
                    if (mode == Mode.DLNA) {
                        when (error.errorCode) {
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> if (!inspected) {
                                inspected = true
                                inspectFormat(p, uri, mime)
                                return
                            }
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> if (retries < 3) {
                                val delay = 1L shl retries++
                                message = "网络中断，${delay} 秒后重连"
                                redraw()
                                val task = Runnable {
                                    if (player === p && av.active && av.currentLoadId() == load) {
                                        LanProxyBypass.install()
                                        p.prepare()
                                    }
                                }
                                retry = task
                                main.postDelayed(task, delay * 1000)
                                return
                            }
                        }
                    }
                    error("播放失败 · " + error.errorCodeName)
                }
            })
            val item = MediaItem.Builder().setUri(uri)
            if (mime.isNotBlank()) item.setMimeType(mime)
            p.setMediaItem(item.build(), start)
            p.playWhenReady = play
            p.prepare()
            main.post(tick)
        } catch (failure: LinkageError) { ReceiverLog.problem("player.link", failure); error("播放器组件不可用 · " + failure.javaClass.simpleName) }
        catch (failure: Exception) { ReceiverLog.problem("player.open", failure); error("无法打开媒体 · " + failure.javaClass.simpleName) }
    }
    // The original DLNA path inspects a bounded prefix only after a parser error.
    // An old reply may arrive after Stop or a subsequent SetAVTransportURI.
    private fun inspectFormat(p: ExoPlayer, uri: String, initial: String) {
        message = "正在识别片源格式"
        redraw()
        probe = inspector.submit {
            val reply = runCatching { MediaProbe.fetch(uri) }.getOrNull()
            main.post {
                if (player !== p || stopped || mode != Mode.DLNA || !av.active || av.currentLoadId() != load) return@post
                val format = reply?.format()
                when {
                    reply == null || format == null -> error("无法识别片源")
                    reply.status() in listOf(401, 403, 404, 410) -> error("片源不可用，请从手机重新投放")
                    reply.status() !in 200..299 || format.nonMedia() -> error("该链接未返回可播放的媒体")
                    format.mime().isEmpty() || format.mime().equals(initial, true) -> error("不支持该片源格式")
                    else -> {
                        val at = position
                        p.setMediaItem(MediaItem.Builder().setUri(uri).setMimeType(format.mime()).build(), at)
                        p.prepare()
                    }
                }
            }
        }
    }

    private fun error(text: String) {
        if (mode == Mode.DLNA) av.onError(load)
        if (mode == Mode.VIDEO) air?.report(airId, 0, -1, 0f, false)
        resetPlayer()
        mode = Mode.IDLE
        message = text
        redraw()
    }
    private val tick = object : Runnable {
        override fun run() {
            if (player == null || stopped) return
            update()
            main.postDelayed(this, 500)
        }
    }
    private var lastPosition = -1L
    private var lastProgress = 0L
    private var lastStall = 0L
    private fun update() {
        val p = player ?: return
        val ready = p.playbackState == Player.STATE_READY
        val now = SystemClock.uptimeMillis()
        val pos = position
        if (pos != lastPosition || !p.playWhenReady) {
            lastPosition = pos
            lastProgress = now
        } else if (now - lastProgress > 6000 && (lastStall == 0L || now - lastStall > 20000)) {
            lastStall = now
            ReceiverLog.snapshot("player.no-progress mode=$mode posMs=$pos state=${p.playbackState} " +
                "bufferMs=${p.totalBufferedDuration} durationMs=${now - lastProgress}")
        }
        if (mode == Mode.DLNA) av.onSnapshot(AvTransport.Snapshot(
            position, duration, p.playWhenReady, ready, p.playbackState == Player.STATE_BUFFERING,
            p.isCurrentMediaItemLive, p.isCurrentMediaItemSeekable, p.playbackParameters.speed), load)
        if (mode == Mode.VIDEO) air?.report(airId, position, duration,
            if (p.playWhenReady) p.playbackParameters.speed else 0f, ready)
        redraw()
    }
    fun playbackOptions(): List<Pair<String, () -> Unit>> {
        val p = player ?: return emptyList()
        val items = mutableListOf<Pair<String, () -> Unit>>()
        fun option(label: String, apply: () -> Unit) {
            items.add(label to { if (player === p) { apply(); screen?.showControls() } })
        }
        for (speed in listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)) {
            option("倍速    ${speed}×" + if (p.playbackParameters.speed == speed) "   ✓" else "") {
                p.setPlaybackSpeed(speed)
            }
        }
        for ((type, title) in listOf(C.TRACK_TYPE_VIDEO to "画质", C.TRACK_TYPE_AUDIO to "音轨", C.TRACK_TYPE_TEXT to "字幕")) {
            val groups = p.currentTracks.groups.filter { it.type == type }
            if (groups.isEmpty()) continue
            option("$title    " + if (type == C.TRACK_TYPE_TEXT) "关闭" else "自动") {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
                    .setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT).build()
            }
            var n = 0
            for (group in groups) for (index in 0 until group.length) {
                if (!group.isTrackSupported(index)) continue
                val f = group.getTrackFormat(index)
                n++
                val label = if (type == C.TRACK_TYPE_VIDEO && f.height > 0) {
                    "${f.width}×${f.height}" + (if (f.frameRate > 0) "  ${(f.frameRate + 0.5f).toInt()} fps" else "") +
                        (if (f.bitrate > 0) "  ${f.bitrate / 1000} kbps" else "")
                } else f.label ?: f.language ?: n.toString()
                option("$title    $label" + if (group.isTrackSelected(index)) "   ✓" else "") {
                    if (p.currentTracks.groups.any { it.mediaTrackGroup == group.mediaTrackGroup }) {
                        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index)).build()
                    }
                }
            }
        }
        return items
    }

    fun toggle() {
        if (mode == Mode.MUSIC) {
            if (air?.remote(if (musicPaused) "play" else "pause") == true) {
                musicMs = position
                musicPaused = !musicPaused
                redraw()
            }
            return
        }
        val p = player ?: return
        if (mode == Mode.DLNA) av.action(if (p.playWhenReady) "Pause" else "Play", emptyMap())
        else p.playWhenReady = !p.playWhenReady
        screen?.showControls()
    }
    fun seek(delta: Long) {
        if (mode == Mode.MUSIC) {
            air?.remote(if (delta < 0) "prev" else "next")
            return
        }
        val p = player ?: return
        if (p.isCurrentMediaItemSeekable) p.seekTo((position + delta).coerceIn(0, duration.takeIf { it > 0 } ?: Long.MAX_VALUE))
        screen?.showControls()
    }
    fun endSession(disconnect: Boolean = true) {
        ReceiverLog.event("session.end mode=$mode local=$disconnect")
        if (mode == Mode.DLNA) av.onInactive(load)
        if (mode == Mode.VIDEO) air?.report(airId, 0, -1, 0f, false)
        if (disconnect && (mode !in listOf(Mode.IDLE, Mode.DLNA) || pin.isNotBlank())) air?.disconnect()
        resetPlayer()
        pin = ""
        message = ""
        mode = Mode.IDLE
        redraw()
        screen?.castEnded()
    }
    private fun resetPlayer() {
        mirrorWifi?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        mirrorWifi = null
        lastPosition = -1L
        lastStall = 0L
        main.removeCallbacks(tick)
        retry?.let(main::removeCallbacks)
        retry = null
        probe?.cancel(true)
        probe = null
        val previous = player
        player = null
        previous?.release()
        if (mode == Mode.MIRROR) air?.surface(null)
        videoAspect = 16f / 9
        videoSize = ""
        softwareVideo = false
        outputFps = 0
        frameStamp = 0
        subtitle = ""
        load = -1L
        airId = 0L
        music.clear()
        musicPaused = false
        musicMs = 0
        musicTotal = 0
        title = ""
        artist = ""
        cover = null
        isAudio = false
        message = ""
    }
    override fun onDestroy() {
        ReceiverLog.event("service.destroy")
        stopped = true
        unregisterReceiver(connectivity)
        main.removeCallbacks(reconnect)
        resetPlayer()
        inspector.shutdownNow()
        music.release()
        endpoint.close()
        air?.close()
        air = null
        super.onDestroy()
    }
}
