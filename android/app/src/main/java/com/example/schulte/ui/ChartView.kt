package com.example.schulte.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * 单局逐步曲线图。
 *
 * 左轴是"每一格用了多少毫秒"（柱），右轴是"累计用时秒数"（面积线）——
 * 和参考应用一致的双轴表达：柱子看哪一步卡住，折线看整体节奏是否平稳。
 *
 * 数据来自 Rust 引擎记录的累计时间戳（[steps]），本类只做几何计算，不做业务判断。
 */
class ChartView(context: Context) : View(context) {

    var palette: Md2Palette = Md2Palette.fromSeed(Md2Palette.DEFAULT_SEED, false)
        set(value) {
            field = value
            invalidate()
        }

    /** 累计微秒，长度 = 格子数。空数组表示无数据。 */
    private var steps: LongArray = LongArray(0)

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        isSubpixelText = true
    }

    /**
     * 轴标签字号。
     *
     * 这里以前是写死的 `24f` 像素：在 1080p 屏（density ≈ 2.75）上只有约 8.7sp，
     * 看着偏小；而且内边距写死 52px，标签一长就被画到控件外面去。
     * 现在字号跟 density 走，内边距按实测文字宽度算。
     */
    private val labelTextSize: Float
        get() = ThemeApplier.dp(context, 11f)

    /** 标签与绘图区之间的空隙。 */
    private val labelGap: Float
        get() = ThemeApplier.dp(context, 6f)

    fun setSteps(newSteps: LongArray) {
        steps = newSteps
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (w * 0.42f).toInt().coerceAtLeast(180)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val pal = palette
        textPaint.textSize = labelTextSize
        if (steps.size < 2) {
            textPaint.color = pal.onSurfaceMuted
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("无逐步数据", width / 2f, height / 2f, textPaint)
            return
        }

        // 每步耗时（毫秒）。第一步相对 0 计算。
        val perStepMs = FloatArray(steps.size)
        var prev = 0L
        var maxStepMs = 1f
        for (i in steps.indices) {
            val delta = (steps[i] - prev).coerceAtLeast(0)
            perStepMs[i] = delta / 1000f
            if (perStepMs[i] > maxStepMs) maxStepMs = perStepMs[i]
            prev = steps[i]
        }
        val totalSec = (steps.last() / 1_000_000f).coerceAtLeast(0.001f)

        // --- 轴标签文本与内边距 -------------------------------------------
        //
        // 内边距不再写死：先量出"最宽的那条标签"占多少像素，再留出空隙。
        // 否则 maxStepMs 一上四位数（比如 1143），左轴标签就会从 padLeft 里
        // 探出去，被控件边界裁掉——这正是截图里 "1143" 缺字的原因。
        textPaint.textSize = labelTextSize
        val leftLabels = listOf("${maxStepMs.toInt()}", "0")
        val rightLabels = listOf("%.1fs".format(totalSec), "0")
        val leftW = leftLabels.maxOf { textPaint.measureText(it) }
        val rightW = rightLabels.maxOf { textPaint.measureText(it) }
        val padLeft = leftW + labelGap * 2
        val padRight = rightW + labelGap * 2
        val padTop = textPaint.textSize + labelGap
        val padBottom = textPaint.textSize + labelGap * 2

        val plotW = width - padLeft - padRight
        val plotH = height - padTop - padBottom
        if (plotW <= 0 || plotH <= 0) return

        // 网格线（3 条水平）。
        gridPaint.color = pal.divider
        for (k in 0..3) {
            val y = padTop + plotH * k / 3f
            canvas.drawLine(padLeft, y, padLeft + plotW, y, gridPaint)
        }

        // 柱状：每步反应时间。
        val n = perStepMs.size
        val slot = plotW / n
        val barW = (slot * 0.62f).coerceAtLeast(2f)
        barPaint.color = Md2Palette.withAlpha(pal.secondary, 0.85f)
        for (i in 0 until n) {
            val hRatio = perStepMs[i] / maxStepMs
            val bh = plotH * hRatio
            val cx = padLeft + slot * i + slot / 2f
            canvas.drawRect(
                cx - barW / 2f,
                padTop + plotH - bh,
                cx + barW / 2f,
                padTop + plotH,
                barPaint,
            )
        }

        // 面积线：累计用时。
        val linePath = Path()
        val fillPath = Path()
        for (i in 0 until n) {
            val x = padLeft + slot * i + slot / 2f
            val ratio = (steps[i] / 1_000_000f) / totalSec
            val y = padTop + plotH * (1f - ratio)
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, padTop + plotH)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(padLeft + slot * (n - 1) + slot / 2f, padTop + plotH)
        fillPath.close()

        fillPaint.color = Md2Palette.withAlpha(pal.primary, 0.14f)
        canvas.drawPath(fillPath, fillPaint)
        linePaint.color = pal.primary
        canvas.drawPath(linePath, linePaint)

        // --- 轴标签 -------------------------------------------------------
        textPaint.color = pal.onSurfaceMuted
        val fm = textPaint.fontMetrics

        // 左轴：右对齐，紧贴绘图区左侧留一点空隙，所以永远在控件内。
        textPaint.textAlign = Paint.Align.RIGHT
        val leftX = padLeft - labelGap
        canvas.drawText(leftLabels[0], leftX, padTop - fm.descent, textPaint)
        canvas.drawText(leftLabels[1], leftX, padTop + plotH - fm.descent, textPaint)

        // 右轴：左对齐，起点是绘图区右边界 + 空隙；padRight 已按最宽标签留够。
        textPaint.textAlign = Paint.Align.LEFT
        val rightX = padLeft + plotW + labelGap
        canvas.drawText(rightLabels[0], rightX, padTop - fm.descent, textPaint)
        canvas.drawText(rightLabels[1], rightX, padTop + plotH - fm.descent, textPaint)

        // 横轴：首尾两个标签改成贴边对齐，避免"1"和"25"被居中算法推到屏幕外。
        val baseY = height - fm.descent - labelGap
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("1", padLeft, baseY, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("$n", padLeft + plotW, baseY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        if (n > 2) {
            canvas.drawText(
                "${n / 2 + 1}",
                padLeft + slot * (n / 2) + slot / 2f,
                baseY,
                textPaint,
            )
        }
    }
}
