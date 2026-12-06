package com.example.schulte.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * 开局倒计时：一圈会走完的环 + 中间的数字。
 *
 * 为什么不用一个 `TextView` 写字：
 *  * 白字直接压在棋盘上，格子缝是浅色背景，字几乎看不见（曾经只剩一根细线）；
 *  * 光秃秃一个数字没有"还剩多久"的量感，3 秒和 1 秒看起来一样。
 *
 * 环的进度是真正的剩余比例，所以不用任何文字说明也能看懂"快开始了"。
 * 环内不留中文——语言无关，也不用为多语言各写一套。
 */
class CountdownRing(ctx: Context) : View(ctx) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val oval = RectF()

    /** 剩余比例，1f = 满，0f = 走完。 */
    private var remaining = 1f

    /** 中间显示的数字（剩余整秒）。 */
    private var label: String = ""

    /** 环本身的颜色；数字用 [textColor2]。 */
    fun configure(ringColor: Int, trackColor: Int, textColor2: Int, textPx: Float, strokePx: Float) {
        arcPaint.color = ringColor
        arcPaint.strokeWidth = strokePx
        trackPaint.color = trackColor
        trackPaint.strokeWidth = strokePx
        textPaint.color = textColor2
        textPaint.textSize = textPx
        invalidate()
    }

    /** 同时更新进度与数字，只触发一次重绘。 */
    fun setProgress(fraction: Float, text: String) {
        remaining = fraction.coerceIn(0f, 1f)
        label = text
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val stroke = arcPaint.strokeWidth
        val inset = stroke / 2f + 1f
        oval.set(inset, inset, w - inset, h - inset)

        // 底环：让"总共有多少"可见，空环看起来像没加载。
        canvas.drawArc(oval, 0f, 360f, false, trackPaint)
        // 进度环从 12 点开始顺时针收缩。
        if (remaining > 0f) {
            canvas.drawArc(oval, -90f, 360f * remaining, false, arcPaint)
        }

        if (label.isNotEmpty()) {
            val cy = h / 2f - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, w / 2f, cy, textPaint)
        }
    }
}
