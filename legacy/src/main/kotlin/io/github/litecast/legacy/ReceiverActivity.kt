/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast.legacy

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.text.InputFilter
import android.text.TextUtils
import android.view.*
import android.widget.*
import io.github.litecast.dlna.Dlna
import io.github.litecast.lyrics.LyricsRepository
import kotlin.math.min

class ReceiverActivity : Activity(), SurfaceHolder.Callback {
    private val unit by lazy { resources.displayMetrics.run { min(widthPixels / 960f, heightPixels / 540f) } }
    private fun px(x: Int) = (unit * x).toInt().coerceAtLeast(1)
    private val ink = Color.rgb(237, 241, 245)
    private val muted = Color.rgb(142, 153, 164)
    private val mint = Color.rgb(103, 199, 161)
    private val navy = Color.rgb(10, 12, 15)
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private lateinit var root: FrameLayout
    private lateinit var video: SurfaceView
    private lateinit var home: FrameLayout
    private lateinit var device: TextView
    private lateinit var address: TextView
    private lateinit var dlna: TextView
    private lateinit var air: TextView
    private lateinit var appleGuide: TextView
    private lateinit var appGuide: TextView
    private lateinit var quality: TextView
    private lateinit var info: TextView
    private lateinit var subtitles: TextView
    private var activeDialog: AlertDialog? = null
    private lateinit var banner: TextView
    private lateinit var dock: LinearLayout
    private lateinit var now: TextView
    private lateinit var time: TextView
    private lateinit var progress: ProgressBar
    private lateinit var music: LinearLayout
    private lateinit var album: ImageView
    private lateinit var song: TextView
    private lateinit var lyric: TextView
    private lateinit var rename: TextView
    private var controlsUntil = 0L
    private var backUntil = 0L
    private var service: ReceiverService? = null
    private var bound = false
    private var autoOpened = false
    private var lastMode = Mode.IDLE
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(component: ComponentName, binder: IBinder) {
            ReceiverLog.event("ui.bound")
            val s = (binder as ReceiverService.LocalBinder).service
            service = s
            s.screen = this@ReceiverActivity
            if (video.holder.surface?.isValid == true) s.attach(video)
            render()
        }
        override fun onServiceDisconnected(component: ComponentName) {
            ReceiverLog.event("ui.service.disconnected")
            service = null
            banner.text = "接收服务已断开，正在重连"
            banner.visibility = View.VISIBLE
        }
    }

    private fun block(color: Int, radius: Int = 12) = GradientDrawable().apply {
        cornerRadius = px(radius).toFloat()
        setColor(color)
    }
    private fun label(value: String, size: Int, color: Int = ink) = TextView(this).apply {
        text = value
        setTextColor(color)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun button(text: String, click: () -> Unit) = label(text, 13).apply {
        isFocusable = true
        gravity = Gravity.CENTER
        setPadding(px(14), 0, px(14), 0)
        background = block(0x0affffff, 24)
        setOnClickListener { click() }
        setOnFocusChangeListener { _, focused ->
            background = block(if (focused) ink else 0x0affffff, 24)
            setTextColor(if (focused) navy else ink)
        }
    }
    private fun FrameLayout.place(v: View, x: Int, y: Int, w: Int, h: Int) {
        addView(v, FrameLayout.LayoutParams(px(w), px(h)).apply {
            leftMargin = px(x)
            topMargin = px(y)
        })
    }
    private fun panel() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun LinearLayout.row(v: View, height: Int) = addView(v, LinearLayout.LayoutParams(match, px(height)))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        ReceiverLog.event("ui.create")
        autoOpened = intent.getBooleanExtra("cast", false)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        video = SurfaceView(this)
        video.holder.addCallback(this)
        root.addView(video, FrameLayout.LayoutParams(match, match, Gravity.CENTER))
        root.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) root.post { fitVideo() }
        }
        home = Standby(this)
        root.addView(home, match, match)
        val content = FrameLayout(this)
        home.addView(content, FrameLayout.LayoutParams(px(960), px(540), Gravity.CENTER))
        content.place(ImageView(this).apply { setImageResource(R.mipmap.lc_ic_launcher) }, 58, 39, 18, 18)
        content.place(label("轻投", 13, muted), 82, 29, 156, 38)
        val buttons = LinearLayout(this).apply { gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL }
        rename = button("改名") { rename() }
        quality = button("画质") { quality() }
        val settings = button("设置") { settings() }
        listOf(rename, button("重新连接") { service?.restart() }, quality,
            button("日志与缓存") { diagnostics() }, settings).forEach {
            buttons.addView(it, LinearLayout.LayoutParams(wrap, px(36)).apply { leftMargin = px(6) })
        }
        content.place(buttons, 300, 29, 602, 38)
        content.place(label("在手机上选择这个名字", 15, 0xffb4bfc8.toInt()), 58, 178, 358, 24)
        device = label("轻投", 64).apply {
            setTypeface(null, Typeface.BOLD)
            setSingleLine(false)
            maxLines = 2
        }
        content.place(device, 56, 204, 365, 93)
        air = label("AirPlay 正在启动", 14, mint)
        dlna = label("DLNA 正在启动", 14, mint)
        content.place(air, 58, 311, 185, 24)
        content.place(dlna, 249, 311, 170, 24)
        address = label("正在连接网络", 13, muted)
        content.place(address, 58, 346, 368, 23)
        fun guide(phone: Boolean, title: String, top: Int): TextView {
            val card = FrameLayout(this).apply {
                background = block(0x0affffff, 5).apply { setStroke(1, 0x1bffffff) }
            }
            content.place(card, 461, top, 441, 124)
            card.place(GuideIcon(this, phone), 18, 18, 17, 17)
            card.place(label(title, 19), 44, 13, 380, 26)
            val body = label("", 15, 0xffc5cdd4.toInt()).apply {
                setSingleLine(false)
                maxLines = 3
                setLineSpacing(px(4).toFloat(), 1f)
                gravity = Gravity.TOP
            }
            card.place(body, 44, 48, 380, 73)
            return body
        }
        appleGuide = guide(true, "iPhone · iPad · Mac", 145)
        appGuide = guide(false, "手机上的视频 App", 283)

        subtitles = label("", 22).apply {
            setSingleLine(false)
            maxLines = 3
            gravity = Gravity.CENTER
            setShadowLayer(px(3).toFloat(), 0f, 1f, Color.BLACK)
            setPadding(px(32), px(4), px(32), px(4))
            visibility = View.GONE
        }
        root.addView(subtitles, FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM).apply { bottomMargin = px(26) })
        info = label("", 14).apply {
            setPadding(px(15), px(8), px(15), px(8))
            background = block(0xbb0a0c0f.toInt(), 6)
            visibility = View.GONE
        }
        root.addView(info, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.RIGHT).apply {
            topMargin = px(26); rightMargin = px(35)
        })

        music = panel().apply {
            gravity = Gravity.CENTER
            setBackgroundColor(navy)
            visibility = View.GONE
        }
        album = ImageView(this)
        music.addView(album, px(170), px(170))
        song = label("", 25).apply { gravity = Gravity.CENTER; setPadding(px(36), 0, px(36), 0) }
        music.row(song, 77)
        lyric = label("", 19, mint).apply { gravity = Gravity.CENTER; setPadding(px(28), 0, px(28), 0) }
        music.row(lyric, 42)
        music.setPadding(0, 0, 0, px(80))
        root.addView(music, match, match)

        dock = panel().apply {
            visibility = View.GONE
            setBackgroundColor(0xcb0a0c0f.toInt())
            setPadding(px(42), px(14), px(42), px(18))
        }
        now = label("", 21)
        time = label("", 14, muted)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        dock.row(now, 30)
        dock.row(progress, 18)
        dock.row(time, 24)
        root.addView(dock, FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM))
        banner = label("", 21).apply {
            gravity = Gravity.CENTER
            background = block(0xf1252d33.toInt())
            setPadding(px(28), px(20), px(28), px(20))
            maxWidth = px(850)
            visibility = View.GONE
        }
        root.addView(banner, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))
        setContentView(root)
        window.setBackgroundDrawable(null)
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                ReceiverLog.event("ui.first-predraw width=${root.width} height=${root.height}")
                root.post { ReceiverLog.event("ui.first-draw-returned") }
                return true
            }
        })
        rename.requestFocus()
        ReceiverService.start(this)
    }

    override fun onStart() {
        super.onStart()
        ReceiverLog.event("ui.start")
        bound = bindService(Intent(this, ReceiverService::class.java), connection, BIND_AUTO_CREATE)
        handler.post(refresh)
    }
    override fun onStop() {
        ReceiverLog.event("ui.stop")
        activeDialog?.dismiss()
        activeDialog = null
        handler.removeCallbacks(refresh)
        service?.let { it.attach(null); it.screen = null }
        service = null
        if (bound) unbindService(connection)
        bound = false
        super.onStop()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        autoOpened = intent.getBooleanExtra("cast", false)
        render()
    }
    override fun surfaceCreated(holder: SurfaceHolder) { ReceiverLog.event("surface.created"); service?.attach(video) }
    override fun surfaceDestroyed(holder: SurfaceHolder) { ReceiverLog.event("surface.destroyed"); service?.attach(null) }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        ReceiverLog.event("surface.changed w=$w h=$h format=$format")
        root.post { fitVideo() }
    }
    private fun fitVideo() {
        val ratio = service?.videoAspect ?: return
        if (root.width == 0 || root.height == 0 || ratio !in 0.1f..10f) return
        val w = min(root.width, (root.height * ratio).toInt())
        val h = min(root.height, (w / ratio).toInt())
        if (video.layoutParams.width != w || video.layoutParams.height != h)
            video.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }
    internal fun render() {
        val s = service ?: return
        val idle = s.mode == Mode.IDLE
        val audio = s.mode == Mode.MUSIC || s.isAudio
        if (lastMode != s.mode) {
            activeDialog?.dismiss()
            activeDialog = null
            controlsUntil = if (s.mode == Mode.MIRROR) 0L else SystemClock.elapsedRealtime() + 3500
            backUntil = 0
            ReceiverLog.event("ui.mode from=$lastMode to=${s.mode}")
            lastMode = s.mode
        }
        home.visibility = if (idle) View.VISIBLE else View.GONE
        if (idle) {
            if (!home.hasFocus()) rename.requestFocus()
            if (device.text.toString() != s.name || appleGuide.text.isEmpty()) {
                val name = s.name
                val units = name.sumOf { if (it.code < 128) 0.55 else 1.0 }
                val size = when { units > 9 -> 30; units > 5.5 -> 42; else -> 64 }
                device.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
                device.text = name
                appleGuide.text = "控制中心 → 屏幕镜像 → 选择「$name」。\n相册和 Safari 里的视频也可以点 AirPlay 按钮。"
                appGuide.text = "播放视频时点 TV / 投屏图标 → 选择「$name」。\n安卓和 iPhone 都可以。"
            }
            quality.text = "画质   " + s.profile().label
            address.text = if (s.address.isEmpty()) "等待网络连接" else "局域网   " + s.address
            dlna.text = "●  DLNA " + s.dlnaState
            dlna.setTextColor(if (s.dlnaReady) mint else muted)
            air.text = "●  AirPlay " + s.airState
            air.setTextColor(if (s.airReady) mint else muted)
        } else fitVideo()
        music.visibility = if (audio) View.VISIBLE else View.GONE
        if (audio) {
            if (s.cover == null) album.setImageResource(R.mipmap.lc_ic_launcher) else album.setImageBitmap(s.cover)
            lyric.text = s.lyric()
            song.text = listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString("  ·  ")
        }
        val show = !idle && s.mode != Mode.MIRROR &&
            (audio || !s.playing || SystemClock.elapsedRealtime() < controlsUntil)
        val details = !idle && !audio && (show || SystemClock.elapsedRealtime() < controlsUntil)
        info.text = if (details) s.videoInfo else ""
        info.visibility = if (info.text.isEmpty()) View.GONE else View.VISIBLE
        subtitles.visibility = if (!idle && !audio && s.subtitle.isNotEmpty()) View.VISIBLE else View.GONE
        subtitles.text = s.subtitle
        val params = subtitles.layoutParams as FrameLayout.LayoutParams
        val gap = px(if (show) 116 else 26)
        if (params.bottomMargin != gap) { params.bottomMargin = gap; subtitles.layoutParams = params }
        dock.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            now.text = s.title
            time.text = Dlna.time(s.position) + "  /  " + (if (s.duration > 0) Dlna.time(s.duration) else "直播") +
                (if (s.mode == Mode.MUSIC) "     ←  →  上一首 / 下一首      确定  播放 / 暂停" else "     ←  →  快退 / 快进      确定  播放 / 暂停      ↓  播放选项")
            progress.progress = (s.position * 1000 / s.duration.coerceAtLeast(1)).toInt().coerceIn(0, 1000)
        }
        val hint = when {
            s.pin.isNotEmpty() -> "AirPlay 配对码     " + s.pin
            SystemClock.elapsedRealtime() < backUntil -> "再按一次返回，断开投屏"
            else -> s.message
        }
        banner.visibility = if (hint.isEmpty()) View.GONE else View.VISIBLE
        banner.text = hint
    }
    internal fun showControls() { controlsUntil = SystemClock.elapsedRealtime() + 4200; render() }
    internal fun castEnded() { if (autoOpened) finish() else render() }
    private fun rename() {
        val s = service ?: return
        val edit = EditText(this).apply {
            setSingleLine()
            setText(s.name)
            selectAll()
            filters = arrayOf(InputFilter.LengthFilter(16))
        }
        activeDialog = AlertDialog.Builder(this).setTitle("投屏名称").setView(edit)
            .setPositiveButton("保存") { _, _ ->
                val next = edit.text.toString().trim().ifBlank { "轻投" }
                if (next != s.name) { s.prefs.edit().putString("name", next).apply(); s.restart() }
            }.setNegativeButton("取消", null).show()
    }
    private fun quality() {
        val s = service ?: return
        val options = VideoProfile.choices
        val labels = options.map {
            "${it.width} × ${it.height}     ${it.fps} 帧" + when {
                it == options.first() -> "    默认"
                it.height > 1080 -> "    需硬件支持"
                else -> ""
            }
        }
        activeDialog = AlertDialog.Builder(this).setTitle("镜像与点播画质")
            .setSingleChoiceItems(labels.toTypedArray(), options.indexOf(s.profile())) { dialog, index ->
                dialog.dismiss()
                s.selectProfile(options[index])
            }.setNegativeButton("取消", null).show()
    }
    private fun playbackMenu(s: ReceiverService) {
        val options = s.playbackOptions()
        if (options.isEmpty()) { showControls(); return }
        activeDialog = AlertDialog.Builder(this).setTitle("播放选项")
            .setItems(options.map { it.first }.toTypedArray()) { _, index -> options[index].second() }
            .setNegativeButton("返回", null).show()
    }
    private fun logAction(action: () -> String, result: (String) -> Unit) {
        ReceiverLog.background({ action() }) { value ->
            if (!isFinishing && bound && service?.mode == Mode.IDLE) result(value)
        }
    }

    private fun logResult(value: String) {
        activeDialog = AlertDialog.Builder(this).setTitle("日志与缓存").setMessage(value)
            .setPositiveButton("知道了", null).show()
    }

    private fun diagnostics() {
        logAction({ ReceiverLog.describe() }) { desc ->
            activeDialog = AlertDialog.Builder(this).setTitle("日志与缓存").setMessage(desc)
                .setPositiveButton("生成报告") { _, _ ->
                    ReceiverLog.event("report.requested")
                    logAction({ ReceiverLog.report() }, ::logResult)
                }
                .setNeutralButton("清理…") { _, _ -> selectCleanup() }
                .setNegativeButton("返回", null).show()
        }
    }

    private fun selectCleanup() {
        val names = arrayOf("清除日志和报告", "清除歌词缓存", "同时清除日志、报告和歌词缓存")
        activeDialog = AlertDialog.Builder(this).setTitle("选择清理内容")
            .setItems(names) { _, index ->
                activeDialog = AlertDialog.Builder(this).setTitle(names[index])
                    .setMessage("删除后无法恢复。保留设置、名称和配对记录。")
                    .setPositiveButton("确认清除") { _, _ ->
                        val context = applicationContext
                        logAction({
                            val logs = index == 1 || ReceiverLog.clearLogs()
                            val cache = index == 0 || LyricsRepository.get(context).clearCache()
                            when {
                                !logs || !cache -> "部分文件无法清除，请检查存储是否可用。"
                                index == 1 -> "已清除歌词缓存。"
                                else -> "已清除所选内容。新的活动会重新生成日志。"
                            }
                        }, ::logResult)
                    }
                    .setNegativeButton("取消", null).show()
            }.setNegativeButton("取消", null).show()
    }
    private fun settings() {
        val s = service ?: return
        val flags = booleanArrayOf(s.prefs.getBoolean("boot", true), s.prefs.getBoolean("pin", false),
            s.prefs.getBoolean("online_match_lyrics", false), s.prefs.getBoolean("dlna", true),
            s.prefs.getBoolean("software_first", false), s.prefs.getBoolean("smooth_video", true))
        activeDialog = AlertDialog.Builder(this).setTitle("接收设置")
            .setMultiChoiceItems(arrayOf("开机自动待命", "AirPlay 需要配对码", "在线歌词（发送曲目信息到歌词服务）", "允许 DLNA 投屏",
                "镜像优先软件解码（默认自动切换，最高 1080p）",
                "平滑横屏镜像（硬解，增加少量延迟）"), flags) { _, i, v -> flags[i] = v }
            .setPositiveButton("保存") { _, _ ->
                val restart = s.prefs.getBoolean("pin", false) != flags[1] || s.prefs.getBoolean("dlna", true) != flags[3] ||
                    s.prefs.getBoolean("software_first", false) != flags[4] ||
                    s.prefs.getBoolean("smooth_video", true) != flags[5]
                s.prefs.edit().putBoolean("boot", flags[0]).putBoolean("pin", flags[1])
                    .putBoolean("online_match_lyrics", flags[2]).putBoolean("dlna", flags[3])
                    .putBoolean("software_first", flags[4]).putBoolean("smooth_video", flags[5]).apply()
                if (restart) s.restart()
            }.setNegativeButton("取消", null).setNeutralButton("停止服务并退出") { _, _ ->
                stopService(Intent(this, ReceiverService::class.java)); finish()
            }.show()
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val s = service ?: return super.onBackPressed()
        when {
            s.pin.isNotEmpty() -> s.endSession()
            s.mode == Mode.IDLE && s.message.isNotEmpty() -> { s.message = ""; render() }
            s.mode == Mode.IDLE -> super.onBackPressed()
            s.mode == Mode.MIRROR || s.mode == Mode.MUSIC -> {
                val t = SystemClock.elapsedRealtime()
                if (t < backUntil) s.endSession() else { backUntil = t + 2200; render() }
            }
            !s.isAudio && s.playing && SystemClock.elapsedRealtime() < controlsUntil -> { controlsUntil = 0; render() }
            else -> s.endSession()
        }
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val s = service
        if (s == null || s.mode == Mode.IDLE) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                if (event.repeatCount == 0) {
                    if (s.mode == Mode.MIRROR) showControls() else s.toggle()
                }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val step = if (event.repeatCount > 6) 30000L else 10000L
                s.seek(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -step else step)
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_INFO -> showControls()
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_DOWN ->
                if (event.repeatCount == 0) {
                    if (keyCode == KeyEvent.KEYCODE_MENU && s.mode == Mode.MIRROR) {
                        ReceiverLog.snapshot("mirror.manual-mark")
                        Toast.makeText(this, "已标记当前时刻，结束投屏后可生成报告", Toast.LENGTH_SHORT).show()
                    } else playbackMenu(s)
                }
            KeyEvent.KEYCODE_MEDIA_STOP -> s.endSession()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }
}
