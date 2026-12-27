/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Adapted from Hoax TV's PlayerEffects, CoverRhythm and StarField:
 * https://github.com/Xzst3/NiSA-Launcher/tree/61d3fc6/hoax-tv/src/cn/hoax/tv
 * LiteCast uses a decorative playback clock in place of audio capture.
 */
package io.github.litecast.legacy

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Draw in the music page's 1920 x 1080 coordinates. The host owns the frame clock. */
internal class ListeningEffects {
    private companion object {
        const val X = 978f
        const val WIDTH = 832f
        const val STEPS = 72
        const val BANDS = 48
        const val STARS = 68
        const val LAYERS = 8
    }

    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val bar = RectF()
    private val trace = Path()
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        shader = LinearGradient(0f, 0f, WIDTH, 0f, intArrayOf(
            0x0049e5fa, 0xff3acbfa.toInt(), 0xff92f9ff.toInt(), 0xffe2deff.toInt(),
            0xffa389ff.toInt(), 0x00e687ff
        ), null, Shader.TileMode.CLAMP)
    }
    private val idle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3.6f
        strokeCap = Paint.Cap.ROUND
        shader = LinearGradient(X, 0f, X + WIDTH, 0f, intArrayOf(
            0x0058efff, 0xae9febff.toInt(), 0xaed6b6ff.toInt(), 0x00ab88ff
        ), floatArrayOf(0f, .4f, .65f, 1f), Shader.TileMode.CLAMP)
    }

    // Precompute the spatial terms. The 48 levels drive the stars and overall
    // motion. The following samples modulate the 71 interior points of the trace.
    private val u = DoubleArray(BANDS + STEPS) {
        if (it < BANDS) it / 47.0 else 1.0 - (it - BANDS) / STEPS.toDouble()
    }
    private val falloff = FloatArray(u.size) { exp(-6 * u[it]).toFloat() }
    private val slope = FloatArray(u.size) { (1 - .25 * u[it]).toFloat() }
    private val levels = FloatArray(u.size)
    private val slow = Oscillator(u.size) { u[it] * 24 }
    private val middle = Oscillator(u.size) { u[it] * 47 }
    private val fast = Oscillator(u.size) { u[it] * 91 }
    private val lowTrace = Oscillator(STEPS) { it * 2 * PI * 2.2 / STEPS }
    private val midTrace = Oscillator(STEPS) { it * 2 * PI * 4.3 / STEPS }
    private val highTrace = Oscillator(STEPS) { it * 2 * PI * 1.4 / STEPS }
    private val taper = FloatArray(STEPS) { sin(PI * it / STEPS).pow(1.35).toFloat() }
    private val detail = FloatArray(STEPS)

    private class Oscillator(n: Int, angle: (Int) -> Double) {
        private val sine = FloatArray(n) { sin(angle(it)).toFloat() }
        private val cosine = FloatArray(n) { cos(angle(it)).toFloat() }
        private var s = 0f
        private var c = 1f

        fun phase(t: Double) {
            s = sin(t).toFloat()
            c = cos(t).toFloat()
        }

        fun at(i: Int) = sine[i] * c + cosine[i] * s
    }

    private fun prepare(t: Double): Float {
        val pulse = .5 + .5 * cos(5.25 * t)
        val boost = (.18 + .26 * pulse).toFloat()
        slow.phase(PI * .5 - 1.94 * t)
        middle.phase(PI * .5 + 3.26 * t)
        fast.phase(1.5 * t)
        var bass = 0f
        var mid = 0f
        var peak = 0f
        for (i in levels.indices) {
            val amount = .46f + .19f * slow.at(i) + .16f * middle.at(i) + .09f * fast.at(i)
            val level = (.09f + falloff[i] * boost + amount * slope[i]).coerceIn(.11f, .99f)
            levels[i] = level
            if (i < BANDS) {
                if (i < 7) bass += level else if (i < 22) mid += level
                peak = max(peak, level)
            }
        }
        mid /= 15f
        bass /= 7f
        for (i in 1 until STEPS) {
            detail[i] = 15f + 17f * (.6f * levels[BANDS + i] + .4f * mid)
        }
        return (.1f * peak + 1.2f * bass + .52f * mid) / 49f
    }

    // Bounded tanh approximation from CoverRhythm avoids a native call for every vertex.
    private fun bend(v: Float): Float {
        val q = v * v
        return v * (135135f + q * (17325f + q * (378f + q))) /
            (135135f + q * (62370f + q * (3150f + q * 28f)))
    }

    private fun drawWave(canvas: Canvas, t: Double, y: Float, unit: Float, strength: Float) {
        canvas.save()
        canvas.translate(X, y)
        for (layer in 0 until LAYERS) {
            val phase = layer / 7.0
            lowTrace.phase(1.75 * t + phase * 2.25)
            midTrace.phase(-1.12 * t + phase * .84)
            highTrace.phase(.9 * t + phase * 2.7)
            trace.rewind()
            trace.moveTo(0f, 0f)
            for (i in 1 until STEPS) {
                val z = 27f * lowTrace.at(i) + detail[i] * midTrace.at(i) + 19f * highTrace.at(i)
                trace.lineTo(WIDTH * i / STEPS, 17.64f * unit * bend(z * strength * taper[i]))
            }
            trace.lineTo(WIDTH, 0f)
            if (layer == 0) {
                // A faint wider stroke keeps the halo inexpensive on Jelly Bean.
                wave.strokeWidth = unit * 5f
                wave.alpha = 24
                canvas.drawPath(trace, wave)
            }
            wave.strokeWidth = unit * if (layer == 0 || layer == 7) 2.2f else 1f
            wave.alpha = when (layer) {
                0 -> 245
                7 -> 204
                else -> 26 + 3 * abs(7 - 2 * layer)
            }
            canvas.drawPath(trace, wave)
        }
        canvas.restore()
    }

    private val speed = DoubleArray(STARS) { .024 + (it * .732051 % 1) * .047 }
    private val lane = DoubleArray(STARS) { (it * .618034 + .019) % 1 }
    private val starColors = intArrayOf(0xffffdfad.toInt(), 0xffb5e8ff.toInt(), 0xfffff9f4.toInt())

    private fun drawStars(canvas: Canvas, t: Double) {
        for (i in 0 until STARS) {
            val x = ((lane[i] + .019 * sin(t * (.44 + speed[i] * 5) + i * 2.47)) * 1920).toFloat()
            val position = i * .414214 + .45 - t * speed[i] * 1.53
            val y = ((position - floor(position)) * 1080).toFloat()
            // Keep stars out of the text, progress bar and controls.
            if (x > X - 59f && x < X + WIDTH + 12f && y > 137f && y < 949f) continue
            val level = levels[i * 13 % BANDS]
            val r = 1.05f + i % 4 * .4f + 1.15f * level
            val halo = if (r > 2.1f) r * 3.4f else r
            val clearance = max(max(108f - x, x - 870f), max(162f - y, y - 924f)) - halo - 2f
            if (clearance <= 0f) continue
            var opacity = min(1f, clearance / 12f) * min(1f, min(y, 1080f - y) / 65f)
            if (y < 128f) opacity *= .22f
            val alpha = ((92f + 148f * level) * opacity).toInt()
            if (alpha < 11) continue
            brush.color = starColors[i % 3]
            if (halo > r) {
                brush.alpha = alpha / 12
                canvas.drawCircle(x, y, halo, brush)
                brush.alpha = alpha / 5
                canvas.drawCircle(x, y, r * 1.8f, brush)
            }
            brush.alpha = alpha
            canvas.drawCircle(x, y, r, brush)
        }
    }

    fun draw(canvas: Canvas, elapsedMs: Long, playing: Boolean, lyrics: Boolean,
             activeLine: Boolean, accent: Int, indicatorY: Float = 443f) {
        val y = if (lyrics) 677f else 505f
        if (!playing) {
            canvas.drawLine(X + 12f, y, X + WIDTH - 12f, y, idle)
            return
        }
        val t = 5.46 + elapsedMs * .001
        val strength = prepare(t)
        drawStars(canvas, t)
        drawWave(canvas, t, y, if (lyrics) 2.15f else 2.53f, strength)
        if (lyrics && activeLine) {
            brush.color = accent
            for (i in 0..2) {
                val pulse = (.5 + .5 * sin(t * 5.24 + i * 1.6)).toFloat()
                val h = if (i == 1) 11f + 5f * pulse else 6f + 4f * pulse
                val x = X - 43f + 8.5f * i
                bar.set(x, indicatorY - h, x + 4.5f, indicatorY + h)
                canvas.drawRoundRect(bar, 2.25f, 2.25f, brush)
            }
        }
    }
}
