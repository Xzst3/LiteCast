/* SPDX-License-Identifier: GPL-3.0-only
 * Layout and transport glyphs adapted from Xzst3/NiSA-Launcher, hoax-tv (61d3fc6).
 * NiSA Launcher Copyright 2026 ybshayu. Adapted for LiteCast audio sessions.
 */
package io.github.litecast.legacy

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import io.github.litecast.lyrics.LyricLine
import io.github.litecast.lyrics.activeLyric
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.min

/**
 * One screen per visible audio session. Static artwork and controls have a separate
 * display list from the lyric and effects layers. No full-screen software bitmap.
 */
internal class ListeningPage(context: Context, private val service: ReceiverService) : FrameLayout(context) {
    private val art = ListeningArt()
    private val effects = ListeningEffects()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }
    private val triangle = Path().apply {
        moveTo(-12f, -16f)
        quadTo(-12f, -21f, -7f, -18f)
        lineTo(17f, -3f)
        quadTo(22f, 0f, 17f, 3f)
        lineTo(-7f, 18f)
        quadTo(-12f, 21f, -12f, 16f)
        close()
    }
    private val rect = RectF()
    private val calendar = Calendar.getInstance()
    private var clock = ""
    private var elapsed = ""
    private var length = ""
    private var title = ""
    private var artist = ""
    private var playing = false
    private var moving = false
    private var previousNext = false
    private var seekable = false
    private var positionMs = 0L
    private var durationMs = 0L
    private var lines: List<LyricLine> = emptyList()
    private var current = -1
    private var first = 0
    private var lastFirst = 0
    private var from = -1
    private var slideStart = 0L
    private var slideLength = 0L
    private var pulseOrigin = 0L
    private var recentUpdate = 0L
    private var pressedButton = NONE
    private var running = false
    private var zoom = 1f
    private var dx = 0f
    private var dy = 0f
    private val controlY get() = if (lines.isEmpty()) 832f else 905f

    private inner class Plane(ctx: Context, private val painter: (Canvas) -> Unit) : View(ctx) {
        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(zoom, zoom)
            painter(canvas)
            canvas.restoreToCount(save)
        }
    }

    private val panel = Plane(context, ::drawPanel)
    private val words = Plane(context, ::drawLyrics)
    private val motion = Plane(context, ::drawMotion)

    init {
        setBackgroundColor(Color.BLACK)
        addView(panel, -1, -1)
        addView(words, -1, -1)
        addView(motion, -1, -1)
        // Let ReceiverActivity own D-pad input, even on touchscreen TV boxes.
        isFocusable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        zoom = min(w / 1920f, h / 1080f).coerceAtLeast(.01f)
        dx = (w - 1920f * zoom) * .5f
        dy = (h - 1080f * zoom) * .5f
    }

    fun update() {
        val now = SystemClock.uptimeMillis()
        val source = service.mode == Mode.MUSIC
        val name = service.title.ifBlank { if (source) "AirPlay 音乐" else "正在播放" }
        val changed = title != name || artist != service.artist || previousNext != source
        title = name
        artist = service.artist
        previousNext = source
        seekable = source || service.audioSeekable
        playing = service.playing
        moving = service.audioAdvancing
        if (changed || !running) {
            pulseOrigin = now
            contentDescription = if (artist.isBlank()) title else "$title · $artist"
        }
        running = true
        art.setCover(service.cover, now)
        durationMs = service.duration.coerceAtLeast(0)
        positionMs = service.position.coerceAtLeast(0)
        elapsed = stamp(positionMs)
        length = when {
            durationMs > 0 -> stamp(durationMs)
            service.audioLive -> "直播"
            else -> "--:--"
        }
        calendar.timeInMillis = System.currentTimeMillis()
        clock = two(calendar.get(Calendar.HOUR_OF_DAY)) + ":" + two(calendar.get(Calendar.MINUTE))
        val next = service.lyricLines
        val reset = changed || next !== lines
        lines = next
        updateCue(now, reset)
        recentUpdate = now
        panel.invalidate()
        words.invalidate()
        motion.invalidate()
    }

    fun stop() {
        running = false
        lines = emptyList()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun updateCue(now: Long, reset: Boolean) {
        val index = if (lines.isEmpty()) -1 else activeLyric(lines, positionMs)
        if (index == current && !reset) return
        lastFirst = first
        from = current
        current = index
        // Keep four real lines at the beginning and end, without wrapping or duplicates.
        first = (index - 1).coerceIn(0, (lines.size - 4).coerceAtLeast(0))
        val animate = !reset && moving && index >= 0 && from >= 0 && index == from + 1
        slideStart = now
        slideLength = if (animate) {
            val remaining = lines.getOrNull(index + 1)?.timeMs?.minus(positionMs) ?: 1000L
            (remaining / 2).coerceIn(0L, 380L)
        } else 0L
        if (slideLength == 0L) { lastFirst = first; from = current }
        words.invalidate()
    }

    private fun slide(now: Long): Float {
        if (slideLength <= 0L) return 1f
        val v = ((now - slideStart).toFloat() / slideLength).coerceIn(0f, 1f)
        return v * v * (3f - 2f * v)
    }

    private fun drawMotion(c: Canvas) {
        if (!running) return
        val now = SystemClock.uptimeMillis()
        // Read the playback clock, including seeks and speed changes, without touching the audio path.
        if (moving && lines.isNotEmpty() && now - recentUpdate >= 72L) {
            positionMs = service.position.coerceAtLeast(0)
            updateCue(now, false)
            recentUpdate = now
        }
        val offset = if (slideLength == 0L) (current - first).toFloat() else
            (from - lastFirst) + (current - first - from + lastFirst) * slide(now)
        effects.draw(c, now - pulseOrigin, moving, lines.isNotEmpty(), current >= 0,
            art.accent, 370f + 73f * offset)
        if (moving && isShown && windowVisibility == VISIBLE) motion.postInvalidateDelayed(48L)
    }

    private fun drawPanel(c: Canvas) {
        if (!running) return
        val time = SystemClock.uptimeMillis()
        if (art.draw(c, time)) panel.postInvalidateDelayed(40L)
        val cues = lines.isNotEmpty()
        val trackY = if (cues) 758f else 626f
        val titleY = if (cues) 197f else 245f
        val artistY = if (cues) 278f else 345f
        titlePaint.typeface = Typeface.DEFAULT_BOLD
        label(c, clock, RIGHT, 87f, 40f, WHITE, 195f, Paint.Align.RIGHT)
        label(c, title, X - 4f, if (artist.isBlank()) (titleY + artistY) / 2 else titleY,
            if (cues) 76f else 86f, WHITE, WIDTH)
        label(c, artist, X, artistY, if (cues) 39f else 44f, SOFT, WIDTH)
        val ratio = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        rect.set(X, trackY - 13f, RIGHT, trackY + 13f)
        pen.color = 0x3effffff
        c.drawRoundRect(rect, 13f, 13f, pen)
        if (ratio > 0) {
            val save = c.save()
            c.clipRect(X, rect.top, X + WIDTH * ratio, rect.bottom)
            pen.color = WHITE
            c.drawRoundRect(rect, 13f, 13f, pen)
            c.restoreToCount(save)
        }
        label(c, elapsed, X, trackY + 56f, 32f, SOFT, 300f)
        label(c, length, RIGHT, trackY + 56f, 32f, SOFT, 300f, Paint.Align.RIGHT)
        for (index in -1..1) drawControl(c, index)
    }

    private fun drawLyrics(c: Canvas) {
        if (!running || lines.isEmpty()) return
        val phase = slide(SystemClock.uptimeMillis())
        val start = lastFirst + (first - lastFirst) * phase
        val save = c.save()
        c.clipRect(X - 4f, 316f, RIGHT + 2f, 635f)
        for (index in lastFirst..min(lines.lastIndex, first + 3)) {
            val row = index - start
            val y = 370f + 73f * row
            val edge = min((y - 340f) / 30f, (619f - y) / 30f).coerceIn(0f, 1f)
            if (edge <= 0) continue
            val focus = when {
                index == current -> phase
                index == from -> 1f - phase
                else -> 0f
            }
            val quiet = when {
                index < current -> .67f
                index > current + 1 -> .57f
                else -> .76f
            }
            val a = (255 * (quiet + (1f - quiet) * focus) * edge).toInt()
            val accent = art.accent
            val color = Color.argb(a, 255 - ((255 - Color.red(accent)) * focus).toInt(),
                255 - ((255 - Color.green(accent)) * focus).toInt(),
                255 - ((255 - Color.blue(accent)) * focus).toInt())
            titlePaint.typeface = if (focus >= .5f) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            label(c, lines[index].text, X - 1f, y, 40f + 12f * focus, color, WIDTH)
        }
        c.restoreToCount(save)
        if (phase < 1f) words.postInvalidateDelayed(32L)
    }

    private fun label(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int,
                      limit: Float, align: Paint.Align = Paint.Align.LEFT) {
        if (text.isBlank()) return
        titlePaint.textSize = size
        titlePaint.textAlign = align
        titlePaint.color = color
        val w = titlePaint.measureText(text)
        if (w > limit) titlePaint.textSize = size * (limit / w).coerceAtLeast(.74f)
        val show = if (w * .74f > limit) TextUtils.ellipsize(text, titlePaint, limit,
            TextUtils.TruncateAt.END).toString() else text
        c.drawText(show, x, y - (titlePaint.ascent() + titlePaint.descent()) / 2f, titlePaint)
    }

    private fun drawControl(c: Canvas, index: Int) {
        val save = c.save()
        c.translate(CENTER + index * STEP, controlY)
        val scale = if (pressedButton == index) 1.29f else 1.48f
        c.scale(if (index < 0) -scale else scale, scale)
        pen.color = if (index == 0 || seekable) WHITE else 0x55ffffff
        when {
            index == 0 && playing -> {
                rect.set(-15f, -21f, -5f, 21f)
                c.drawRoundRect(rect, 2.5f, 2.5f, pen)
                rect.offset(20f, 0f)
                c.drawRoundRect(rect, 2.5f, 2.5f, pen)
            }
            index == 0 -> {
                c.scale(1.12f, 1.12f)
                c.drawPath(triangle, pen)
            }
            previousNext -> {
                c.translate(-6f, 0f)
                c.drawPath(triangle, pen)
                rect.set(19f, -19f, 25f, 19f)
                c.drawRoundRect(rect, 3f, 3f, pen)
            }
            else -> {
                c.scale(.78f, .88f)
                c.translate(-15f, 0f)
                c.drawPath(triangle, pen)
                c.translate(29f, 0f)
                c.drawPath(triangle, pen)
            }
        }
        c.restoreToCount(save)
    }

    private fun hit(event: MotionEvent): Int {
        if (abs((event.y - dy) / zoom - controlY) > 77f) return NONE
        val x = (event.x - dx) / zoom
        for (i in -1..1) if ((i == 0 || seekable) && abs(x - CENTER - i * STEP) <= 110f) return i
        return NONE
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!running) return false
        val key = hit(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pressedButton = key
            MotionEvent.ACTION_MOVE -> if (pressedButton != key) pressedButton = NONE
            MotionEvent.ACTION_UP -> {
                val click = key != NONE && key == pressedButton
                pressedButton = NONE
                if (click) {
                    if (key == 0) performClick() else service.seek(key * 10000L)
                }
            }
            MotionEvent.ACTION_CANCEL -> pressedButton = NONE
        }
        panel.invalidate()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (running) service.toggle()
        return true
    }

    private companion object {
        const val X = 978f
        const val WIDTH = 832f
        const val RIGHT = X + WIDTH
        const val CENTER = X + WIDTH / 2
        const val STEP = 276f
        const val WHITE = -0x305
        const val SOFT = -0x36000001
        const val NONE = 99

        fun two(n: Long) = if (n < 10) "0$n" else n.toString()
        fun two(n: Int) = two(n.toLong())
        fun stamp(ms: Long): String {
            val seconds = ms / 1000
            return if (seconds >= 3600)
                (seconds / 3600).toString() + ":" + two(seconds / 60 % 60) + ":" + two(seconds % 60)
            else two(seconds / 60) + ":" + two(seconds % 60)
        }
    }
}
