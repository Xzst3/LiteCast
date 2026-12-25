/*
 * Copyright (C) 2026 LiteCast contributors
 * SPDX-License-Identifier: GPL-3.0-only
 */
package io.github.litecast.legacy

import android.content.Context
import android.graphics.*
import android.view.View
import android.widget.FrameLayout

/** Same standby gradient as TvTheme.graphite, without a screen-sized bitmap. */
internal class Standby(context: Context) : FrameLayout(context) {
    private val paint = Paint(Paint.DITHER_FLAG)
    init { setWillNotDraw(false) }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w < 1 || h < 1) return
        paint.shader = RadialGradient(0f, 0f, 1f,
            intArrayOf(0xFF283C45.toInt(), 0xFF1B282F.toInt(), 0xFF0C1318.toInt()),
            floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setScale(w * .82f, h * .98f); postTranslate(w * .16f, h * .46f) })
            }
    }
    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        super.onDraw(canvas)
    }
}

/** Small line icons that predate platform vector drawables. */
internal class GuideIcon(context: Context, private val phone: Boolean) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f
        color = 0xFF81AA9E.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = if (phone) RectF(5.5f, 1.5f, 18.5f, 22.5f) else RectF(1.5f, 4f, 22.5f, 20f)
    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / 24f, height / 24f)
        canvas.drawRoundRect(rect, 2.5f, 2.5f, pen)
        if (phone) canvas.drawLine(11f, 19.5f, 13f, 19.5f, pen)
        else {
            canvas.drawLine(10f, 9f, 15f, 12f, pen)
            canvas.drawLine(15f, 12f, 10f, 15f, pen)
            canvas.drawLine(10f, 15f, 10f, 9f, pen)
        }
        canvas.restore()
    }
}
