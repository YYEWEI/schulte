package com.example.schulte.ui

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

/**
 * 舒尔特方格棋盘。
 *
 * 关键设计：**点过的格子不留下任何视觉痕迹**。
 * 这是舒尔特训练的标准做法，也是刻意为之——如果消掉的格子变色，玩家可以靠
 * "哪里变灰了"来辅助定位，测出来的就不是视觉搜索速度了。因此这里不画已消除
 * 状态、不做消除动画，格子外观在整局中保持不变（"隐藏"模式除外，那是规则本身
 * 要求点过即消失）。
 *
 * 反馈以听觉与触觉为主，视觉上只有进度数字在变。唯一的例外是**按下瞬间的
 * 涟漪**：它随手指抬起就开始消散，几百毫秒后不留任何痕迹，所以不构成"哪里
 * 已经点过"的线索。涟漪也**不区分对错**——对和错用同一种颜色，否则玩家可以
 * 光看颜色判断自己点没点对，训练就失去意义了。
 *
 * 自绘而不是 N×N 个 TextView：49 个 View 的测量/布局在低端机上肉眼可见，
 * 自绘只有一个 View，命中测试也只是一次矩形包含判断。
 */
class GridView(context: Context) : View(context) {

    /** 点按某个格子（索引 = row * size + col）。 */
    var onCellTap: ((Int) -> Unit)? = null

    /** 点击动画开关。关掉后点格子没有任何视觉反馈。 */
    var tapAnimationEnabled: Boolean = true

    /** 配色。设置后自动重绘。 */
    var palette: Md2Palette = Md2Palette.fromSeed(Md2Palette.DEFAULT_SEED, false)
        set(value) {
            field = value
            invalidate()
        }

    private var size = 5
    private var values: ByteArray = ByteArray(25)

    /** 该格是否应隐藏数字（"隐藏"模式里已消除的格子）。 */
    private var hidden: BooleanArray = BooleanArray(25)

    /**
     * 回放时高亮的格子索引，-1 表示不高亮。
     *
     * 只用于结果页的回放：那是"重放过程"，需要让用户看见点到哪了；与实战中
     * 不留痕迹的原则不冲突。
     */
    private var highlight: Int = -1

    /**
     * 是否处于"开局遮挡"状态。
     *
     * 为 true 时每格都画成主色实心块、不画数字——和参考应用一样逐格盖住，
     * 而不是盖一整块布。这样玩家能看到格子布局，但看不到任何数字。
     */
    var covered: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 正在扩散涟漪的格子；-1 表示没有。 */
    private var rippleIndex: Int = -1

    /** 涟漪进度 0..1，由 [rippleAnimator] 推进。 */
    private var rippleProgress: Float = 0f

    /** 涟漪亮度 0..1：先冲满再淡出，见 [playRipple]。 */
    private var rippleIntensity: Float = 0f

    private var rippleAnimator: ValueAnimator? = null

    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isSubpixelText = true
    }

    private val cellRects = arrayOfNulls<RectF>(MAX_CELLS)
    private var gapPx = 0f
    private var cornerPx = 0f

    /**
     * 整个棋盘共用的字号（像素）。
     *
     * 所有格子用同一个字号：早先按位数分别取系数，导致"1~9"明显比"10~25"大，
     * 一眼就能看出不齐。现在按最大值的位数定一个字号，全盘统一。
     */
    private var cellTextSizePx = 0f

    /** 棋盘内容变化后调用。 */
    fun update(size: Int, values: ByteArray, hidden: BooleanArray) {
        val sizeChanged = this.size != size
        this.size = size
        this.values = values
        this.hidden = hidden

        // 注意：这里**不能**取消涟漪。
        //
        // 点击流程是 playRipple() → onCellTap() → 界面刷新 → update()。
        // 上一版在 update() 里无条件 cancel，结果刚启动的动画立刻被自己
        // 掐掉，用户看到的就是"点一下闪一下、基本没有"。涟漪是纯视觉反馈，
        // 和棋盘内容无关，内容更新不该打断它。
        if (sizeChanged) {
            clearRipple()
            // 清空整张表，而不是只清前 size² 个：从 10×10 切回 3×3 时，
            // 后面 91 个旧矩形如果不抹掉，onDraw/onTouchEvent 虽然按 total 循环
            // 不会画到它们，但一旦尺寸再变大就会拿到上一轮残留的坐标。
            cellRects.fill(null)
            cellTextSizePx = 0f
            requestLayout()
        }
        invalidate()
    }

    /** 设置回放高亮的格子；-1 清除。 */
    fun setHighlight(index: Int) {
        if (highlight == index) return
        highlight = index
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        // 正方形：取短边，避免不同屏幕比例下格子被拉成长方形。
        val side = min(w, h)
        setMeasuredDimension(side, side)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gapPx = ThemeApplier.dp(context, 4f)
        cornerPx = ThemeApplier.dp(context, 10f)
        layoutCells(w)
    }

    private fun layoutCells(w: Int) {
        if (size <= 0) return
        val total = size * size
        val usable = w - gapPx * (size - 1)
        val cell = usable / size
        for (i in 0 until total) {
            val r = i / size
            val c = i % size
            val left = c * (cell + gapPx)
            val top = r * (cell + gapPx)
            cellRects[i] = RectF(left, top, left + cell, top + cell)
        }

        val maxValue = size * size
        val digits = maxValue.toString().length
        val factor = if (digits <= 1) 0.46f else if (digits == 2) 0.38f else 0.30f
        cellTextSizePx = cell * factor
    }

    override fun onDraw(canvas: Canvas) {
        val pal = palette
        val total = size * size
        if (cellTextSizePx <= 0f && width > 0) layoutCells(width)

        for (i in 0 until total) {
            val rect = cellRects.getOrNull(i) ?: continue

            // 底色：遮挡 > 回放高亮 > 常态。已消除不改变底色。
            cellPaint.color = when {
                covered -> pal.cellCover
                i == highlight -> pal.primaryLight
                else -> pal.cellIdle
            }
            canvas.drawRoundRect(rect, cornerPx, cornerPx, cellPaint)

            if (covered) continue
            if (hidden.getOrNull(i) == true) continue
            val value = values.getOrNull(i)?.toInt()?.and(0xFF) ?: continue

            textPaint.textSize = cellTextSizePx
            textPaint.color = if (i == highlight) pal.onPrimary else pal.onSurface

            val fm = textPaint.fontMetrics
            val textY = rect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(value.toString(), rect.centerX(), textY, textPaint)
        }

        drawRipple(canvas)
    }

    /**
     * 按下反馈：格子本身"按下去"一下，再弹回。
     *
     * 颜色**不用主色**——用户明确要求"无色，和背景一样的点击效果"。所以这里
     * 取格子自己的底色 [Md2Palette.cellIdle] 作为基准，靠**明度**差异显影：
     * 亮色主题下压暗一点，暗色主题下提亮一点，看起来就是格子被按凹/按亮了
     * 一下，而不是刷了一块彩色。
     *
     * 半径给满格内切圆，不区分对错，不残留。
     */
    private fun drawRipple(canvas: Canvas) {
        if (rippleIndex < 0 || rippleIntensity <= 0.001f) return
        val rect = cellRects.getOrNull(rippleIndex) ?: return
        // 半径直接给满格，不再从 0 扩散：格子小的时候"从中心长出来"根本看不清。
        val radius = min(rect.width(), rect.height()) * 0.62f
        // 与格子底色同色系，只改明度：亮色主题压暗、暗色主题提亮。
        ripplePaint.color = if (palette.isDark) {
            Md2Palette.lighten(palette.cellIdle, 0.10f)
        } else {
            Md2Palette.darken(palette.cellIdle, 0.07f)
        }
        ripplePaint.alpha = (rippleIntensity * 255f).toInt().coerceIn(0, 255)
        ripplePaint.style = Paint.Style.FILL
        canvas.drawCircle(rect.centerX(), rect.centerY(), radius, ripplePaint)
    }

    /** 清掉涟漪状态，不留残影。 */
    private fun clearRipple() {
        rippleAnimator?.cancel()
        rippleAnimator = null
        rippleIndex = -1
        rippleProgress = 1f
        rippleIntensity = 0f
    }

    /**
     * 页面切走（navigate 的 removeAllViews）时动画仍会跑完 260ms 并 invalidate
     * 一个已脱离窗口的 View。detach 时主动清掉：不碰 update() 的语义
     * （那里无条件 cancel 是 0.1.1 的真实 bug），只在生命周期边界收口。
     */
    override fun onDetachedFromWindow() {
        clearRipple()
        super.onDetachedFromWindow()
    }

    /**
     * 按下反馈：先快速亮起，再慢慢淡出。
     *
     * 两段式是刻意的。只用一段"扩散+淡出"的话，动画从 0 开始，而点击后
     * 棋盘几乎立刻重绘，视觉上等于什么都没发生。现在按下瞬间就有一个
     * 明显的亮块（0→1 用 90ms，快到几乎立刻可见），随后 200ms 淡出，
     * 手感是"按下去有东西"，而不是"闪一下没了"。
     */
    private fun playRipple(index: Int) {
        rippleAnimator?.cancel()
        rippleIndex = index
        rippleProgress = 0f
        rippleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            // 前 35% 的时间冲到满亮，剩下的时间淡出。
            addUpdateListener {
                val t = it.animatedValue as Float
                rippleProgress = t
                rippleIntensity = if (t < 0.35f) t / 0.35f else (1f - t) / 0.65f
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
        val x = event.x
        val y = event.y
        val total = size * size
        for (i in 0 until total) {
            val rect = cellRects.getOrNull(i) ?: continue
            if (rect.contains(x, y)) {
                if (tapAnimationEnabled) playRipple(i)
                onCellTap?.invoke(i)
                return true
            }
        }
        return true
    }

    private companion object {
        /** MAX_SIZE(10) 的平方，与 Rust 侧一致。 */
        const val MAX_CELLS = 100
    }
}
