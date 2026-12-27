/* SPDX-License-Identifier: GPL-3.0-only
 * Backdrop and blur adapted for LiteCast from Xzst3/NiSA-Launcher
 * hoax-tv/ListeningView.java and BoxBlur.java (61d3fc6).
 * NiSA Launcher, Copyright 2026 ybshayu.
 */
package io.github.litecast.legacy

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import java.util.Random
import kotlin.math.sin

/** All positions are in the player's 1920 x 1080 coordinate system. */
internal class ListeningArt {
    private class Layer(val source: Bitmap, val cover: BitmapShader, val light: Bitmap, val accent: Int)

    private val album = RectF(108f, 162f, 870f, 924f)
    private val screen = RectF(0f, 0f, 1920f, 1080f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val fallback by lazy(LazyThreadSafetyMode.NONE) { sunset() }
    private var current: Layer? = null
    private var previous: Layer? = null
    private var changed = 0L
    val accent: Int get() = current?.accent ?: GOLD

    /** The caller owns the bitmaps. Hold at most two covers during a transition. */
    fun setCover(bitmap: Bitmap?, nowMs: Long) {
        val source = if (bitmap == null || bitmap.isRecycled) fallback else bitmap
        if (source === current?.source) return
        val face = BitmapShader(source, CLAMP, CLAMP)
        val scale = maxOf(album.width() / source.width, album.height() / source.height)
        val matrix = Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate(album.centerX() - source.width * scale / 2f,
            album.centerY() - source.height * scale / 2f)
        face.setLocalMatrix(matrix)

        // Blur the cropped artwork at thumbnail resolution only when it changes.
        val tiny = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(tiny)
        c.drawColor(0xff35415f.toInt())
        val s = maxOf(W.toFloat() / source.width, H.toFloat() / source.height)
        val dx = (W - source.width * s) / 2f
        val dy = (H - source.height * s) / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        c.drawBitmap(source, null, RectF(dx, dy, W - dx, H - dy), p)
        val tint = blur(tiny)
        val warm = Color.red(tint) + 5 >= Color.blue(tint) && Color.red(tint) + 20 >= Color.green(tint)
        fun wash(shader: Shader) {
            p.shader = shader
            c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
        }
        wash(LinearGradient(0f, 0f, 79f, 48f,
            intArrayOf(0x380b0d1e, 0x940e0e22.toInt(), 0xd9070816.toInt()), null, CLAMP))
        wash(RadialGradient(24f, 21f, 40f, 0x72000000 or tint, tint, CLAMP))
        wash(LinearGradient(0f, 48f, 0f, 26.4f, 0x4504081c, 0x0004081c, CLAMP))
        wash(LinearGradient(35.4f, 0f, 75f, 0f,
            intArrayOf(0x00100918, 0x22100918, 0x120e0a18, 0x000e091a),
            floatArrayOf(0f, .22f, .8f, 1f), CLAMP))
        // Bake both soft shadows into the light texture. No mask filter on the TV's display canvas.
        val background = Bitmap.createBitmap(192, 108, Bitmap.Config.ARGB_8888)
        val light = Canvas(background)
        p.shader = null
        light.drawBitmap(tiny, null, RectF(0f, 0f, 192f, 108f), p)
        val shadow = RectF(album.left / 10f, album.top / 10f, album.right / 10f, album.bottom / 10f)
        p.color = 0xff14081b.toInt()
        p.setShadowLayer(5.6f, 0f, 3.2f, 0x550d0618)
        light.drawRoundRect(shadow, RADIUS / 10f, RADIUS / 10f, p)
        p.setShadowLayer(1.5f, 0f, 1.2f, 0x2d0a0518)
        light.drawRoundRect(shadow, RADIUS / 10f, RADIUS / 10f, p)
        previous = current
        current = Layer(source, face, background, if (warm) GOLD else ICE)
        changed = nowMs
    }

    /** True while the parent should schedule another fade frame, even if paused. */
    fun draw(canvas: Canvas, nowMs: Long): Boolean {
        if (current?.source?.isRecycled != false) setCover(null, nowMs)
        val next = current ?: return false
        val elapsed = (nowMs - changed).coerceAtLeast(0L)
        if (elapsed >= 380L || previous?.source?.isRecycled == true) previous = null
        val old = previous
        val alpha = if (old == null) 255 else (elapsed * 255 / 380).toInt()
        paint.color = Color.WHITE
        if (old != null) canvas.drawBitmap(old.light, null, screen, paint)
        paint.alpha = alpha
        canvas.drawBitmap(next.light, null, screen, paint)
        if (old != null) {
            paint.alpha = 255
            paint.shader = old.cover
            canvas.drawRoundRect(album, RADIUS, RADIUS, paint)
        }
        paint.alpha = alpha
        paint.shader = next.cover
        canvas.drawRoundRect(album, RADIUS, RADIUS, paint)
        paint.shader = null
        return old != null
    }

    /** Three separable box passes with clamped edges. Return RGB without the opaque alpha. */
    private fun blur(bitmap: Bitmap): Int {
        val pixels = IntArray(W * H)
        val row = IntArray(W)
        bitmap.getPixels(pixels, 0, W, 0, 0, W, H)
        fun pass(length: Int, count: Int, step: Int, pitch: Int) {
            for (line in 0 until count) {
                val base = line * pitch
                var r = 0
                var g = 0
                var b = 0
                for (j in -6..6) {
                    val v = pixels[base + maxOf(0, j) * step]
                    r += Color.red(v)
                    g += Color.green(v)
                    b += Color.blue(v)
                }
                for (i in 0 until length) {
                    row[i] = Color.rgb(r / 13, g / 13, b / 13)
                    val add = pixels[base + minOf(length - 1, i + 7) * step]
                    val sub = pixels[base + maxOf(0, i - 6) * step]
                    r += Color.red(add) - Color.red(sub)
                    g += Color.green(add) - Color.green(sub)
                    b += Color.blue(add) - Color.blue(sub)
                }
                for (i in 0 until length) pixels[base + i * step] = row[i]
            }
        }
        repeat(3) {
            pass(W, H, 1, W)
            pass(H, W, W, 1)
        }
        bitmap.setPixels(pixels, 0, W, 0, 0, W, H)
        return pixels[20 * W + 22] and 0xffffff
    }

    /** Original sunset, layered shoreline and sailboat. Rasterized once on demand. */
    private fun sunset(): Bitmap {
        val result = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val c = Canvas(result)
        c.scale(512f / 1200f, 512f / 1200f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        val path = Path()
        val rng = Random(178238L)
        fun rgb(color: Int) = color or Color.BLACK
        fun shape(color: Int, vararg points: Int) {
            p.color = rgb(color)
            path.rewind()
            path.moveTo(points[0].toFloat(), points[1].toFloat())
            for (i in 2 until points.size step 2) path.lineTo(points[i].toFloat(), points[i + 1].toFloat())
            path.close()
            c.drawPath(path, p)
        }
        p.shader = LinearGradient(0f, 0f, 0f, 756f,
            intArrayOf(rgb(0x512445), rgb(0xa43858), rgb(0xeb6254), rgb(0xff9961), rgb(0xffcb79)),
            floatArrayOf(0f, .26f, .58f, .85f, 1f), CLAMP)
        c.drawRect(0f, 0f, 1200f, 760f, p)
        p.shader = RadialGradient(677f, 493f, 567f, 0x88ffba58.toInt(), 0x00ffb45b, CLAMP)
        c.drawRect(0f, 0f, 1200f, 760f, p)
        p.shader = LinearGradient(0f, 275f, 0f, 711f, rgb(0xfff5b8), rgb(0xffcc6f), CLAMP)
        c.drawCircle(677f, 493f, 218f, p)
        p.shader = null
        p.color = 0x39ffe1a0
        c.drawOval(RectF(70f, 337f, 380f, 347f), p)
        c.drawOval(RectF(292f, 480f, 742f, 490f), p)
        c.drawOval(RectF(745f, 392f, 1270f, 404f), p)
        p.color = rgb(0xfff0ce)
        path.moveTo(-54f, -18f)
        path.quadTo(-21f, -24f, 1f, -6f)
        path.quadTo(18f, -27f, 58f, -23f)
        path.quadTo(20f, -16f, 4f, 11f)
        path.quadTo(-19f, -10f, -54f, -18f)
        path.close()
        fun bird(x: Float, y: Float, size: Float, tilt: Float) {
            c.save()
            c.translate(x, y)
            c.rotate(tilt)
            c.scale(size, size)
            c.drawPath(path, p)
            c.restore()
        }
        bird(245f, 269f, 1f, -10f)
        bird(337f, 214f, .64f, -5f)
        bird(161f, 225f, .37f, 7f)

        fun ridge(color: Int, vararg points: Int) {
            path.rewind()
            path.moveTo(0f, 762f)
            var noise = 0f
            for (j in 2 until points.size step 2) {
                val start = points[j - 2]
                val y = points[j - 1]
                val slope = (points[j + 1] - y).toFloat() / (points[j] - start)
                for (i in start until points[j] step 4) {
                    noise = noise * .86f + (rng.nextFloat() - .5f) * 4f
                    path.lineTo(i.toFloat(), y + (i - start) * slope + noise)
                }
            }
            path.lineTo(1204f, 762f)
            path.close()
            p.color = rgb(color)
            c.drawPath(path, p)
        }
        ridge(0xea7961, -4,452, 170,549, 312,536, 465,584, 595,653, 690,655, 796,624, 962,534, 1008,539, 1140,449, 1206,462)
        ridge(0xca5552, -4,464, 81,469, 223,560, 310,576, 440,606, 544,664, 656,694, 821,630, 918,610, 1007,553, 1206,435)
        ridge(0xa63c51, -4,432, 100,505, 211,546, 308,556, 483,662, 671,709, 801,689, 948,651, 1022,569, 1080,561, 1206,479)
        ridge(0x712448, -4,520, 186,601, 328,642, 400,686, 518,713, 701,761, 824,716, 889,695, 945,693, 1098,615, 1206,587)
        p.shader = LinearGradient(0f, 756f, 0f, 1200f,
            intArrayOf(rgb(0xffb264), rgb(0xf37d58), rgb(0x953353), rgb(0x581f42)),
            floatArrayOf(0f, .22f, .75f, 1f), CLAMP)
        c.drawRect(0f, 756f, 1200f, 1200f, p)
        p.shader = null
        repeat(360) {
            val x = rng.nextFloat() * 1200f
            val y = 756f + rng.nextFloat() * 425f
            p.color = if (it % 3 == 0) 0x26fffbdd else 0x18712448
            c.drawRect(x, y, x + 8f + 95f * rng.nextFloat(), y + 1.6f, p)
        }
        p.color = rgb(0xffe091)
        repeat(220) {
            val t = rng.nextFloat().let { it * it }
            val y = 757f + t * 365f
            val x = 677f + sin(t * 24f) * 22f - 166f * t +
                (rng.nextFloat() - .5f) * rng.nextFloat() * 258f * (1f - t * .52f)
            val width = (9f + 63f * rng.nextFloat()) * (1f - t * .45f)
            p.alpha = ((1f - t) * (75f + 170f * rng.nextFloat())).toInt()
            c.drawRect(x - width / 2f, y, x + width / 2f, y + 1.4f + rng.nextFloat() * 3f, p)
        }
        shape(0x411939, 0,589, 102,642, 156,692, 260,719, 419,764, 488,786, 210,809, 0,819)
        shape(0x411939, 1200,670, 1075,745, 1018,756, 874,822, 1200,846)
        shape(0x251333, 0,705, 136,767, 190,869, 336,907, 226,935, 416,988, 581,1200, 0,1200)
        shape(0x251333, 1200,862, 1082,901, 1021,991, 781,1051, 569,1200, 1200,1200)
        c.translate(817f, 905f)
        c.scale(.9f, .9f)
        shape(0x251333, -52,-7, 52,-7, 37,2, -38,2)
        c.drawRect(0f, -114f, 2f, -7f, p)
        shape(0xfff2cf, -5,-110, -5,-14, -40,-14, -30,-52)
        shape(0xe79d75, 5,-90, 5,-15, 42,-15, 24,-49)
        p.color = 0x60411939
        c.drawRect(-30f, 5f, 28f, 7f, p)
        c.drawRect(-16f, 12f, 27f, 14f, p)
        return result
    }

    private companion object {
        const val W = 84
        const val H = 48
        const val RADIUS = 52f
        const val GOLD = 0xffffe9c1.toInt()
        const val ICE = 0xffcdf9ff.toInt()
        val CLAMP = Shader.TileMode.CLAMP
    }
}
