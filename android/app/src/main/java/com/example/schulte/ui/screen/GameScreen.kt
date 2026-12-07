package com.example.schulte.ui.screen

import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.schulte.R
import com.example.schulte.app.AppHost
import com.example.schulte.engine.NativeEngine
import com.example.schulte.engine.RuleIds
import com.example.schulte.ui.CountdownRing
import com.example.schulte.ui.GridView
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Type

/**
 * 对局界面。
 *
 * 三个刻意的交互决定：
 *
 * 1. **点过的格子不留痕迹**。棋盘外观整局不变，进度只体现在顶栏数字里。
 *    消掉的格子一变色，玩家就能靠"哪里变灰了"辅助定位，测的就不是视觉搜索了。
 *
 * 2. **开局逐格盖住，3 秒倒计时后自动开始；点一下立刻开始**。
 *    遮挡是每格一个主色实心块（不是盖一整块布），玩家看得到格子布局、
 *    看不到任何数字。这样既能避免提前扫图，又不会让人失去方位感。
 *
 * 3. **顶栏用图标而不是文字**。重来/配色/退出都是自绘矢量图标，
 *    一套图标按主题 tint，不需要为每种配色各做一份。
 */
class GameScreen(
    private val host: AppHost,
    private val engine: NativeEngine,
    private val size: Int,
    private val ruleId: String,
    /** 开局是否走 3 秒遮挡倒计时；关掉则棋盘立刻亮出并起表。 */
    private val countdownEnabled: Boolean = true,
    /** 点击格子的动画是否开启。 */
    private val tapAnimationEnabled: Boolean = true,
    private val onFinished: (NativeEngine.Snapshot) -> Unit,
    private val onRestart: () -> Unit,
    private val onQuit: () -> Unit,
) {
    private val ui = host.ui

    private lateinit var timeText: TextView
    private lateinit var errText: TextView

    /** 随机模式下「下一个要点哪个」——这个顺序推不出来，必须显示。 */
    private lateinit var progressText: TextView
    private lateinit var grid: GridView
    private lateinit var countdownRing: CountdownRing
    private lateinit var clockIcon: ImageView
    /** 倒计时数字 + 提示语的整体容器，开局时整块隐藏。 */

    private var ticker: Runnable? = null
    private var gateTicker: Runnable? = null
    private var countdown = COUNTDOWN_SECONDS
    private var started = false
    private var stopped = false

    /** 构建视图树。计时不在这里开始——要等遮挡撤掉。 */
    fun build(): View {
        val palette = host.palette
        val root = ui.column()
        root.setPadding(ui.dpi(12f), ui.dpi(10f), ui.dpi(12f), ui.dpi(12f))

        // --- 顶栏：计时 | 进度 | 错误 | 重来 | 配色 | 退出 --------------------
        val top = ui.row()

        val timerChip = ui.row().apply {
            background = ThemeApplier.cardBackground(palette.surface, 10f, host.activity)
            val ph = ui.dpi(10f)
            val pv = ui.dpi(6f)
            setPadding(ph, pv, ph, pv)
            // 计时条只在"不强制"时是个跳过按钮：点它等于点棋盘，立刻开局。
            // "强制"开着的时候它不能抢跑——否则绕过遮挡只要点一下这里，
            // 强制就形同虚设。所以 clickable 也跟着开关走，而不是点了没反应。
            isClickable = !countdownEnabled
            isFocusable = !countdownEnabled
            contentDescription = if (countdownEnabled) "计时" else "跳过倒计时并开始"
            setOnClickListener {
                if (started) return@setOnClickListener
                host.feedback.uiClick()
                startNow()
            }
        }
        // 倒计时就长在计时位上，不再浮在棋盘中间。
        //
        // 环本身就是剩余比例，3→2→1 有连续的视觉变化，所以一个字都不用写，
        // 也不需要在棋盘上再压一层东西挡住数字。倒计时结束后这个环消失，
        // 同一个位置换回秒表图标 + 计时数字。
        countdownRing = CountdownRing(host.activity).apply {
            configure(
                ringColor = palette.primary,
                trackColor = withAlpha(palette.primary, 0.22f),
                textColor2 = palette.onBackground,
                textPx = ui.dp(15f),
                strokePx = ui.dp(2.5f),
            )
            setProgress(1f, "$COUNTDOWN_SECONDS")
        }
        val ringBox = ui.dpi(24f)
        timerChip.addView(
            countdownRing,
            LinearLayout.LayoutParams(ringBox, ringBox).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
        )

        clockIcon = ImageView(host.activity).apply {
            setImageResource(R.drawable.ic_clock)
            colorFilter = android.graphics.PorterDuffColorFilter(
                palette.onSurfaceMuted,
                android.graphics.PorterDuff.Mode.SRC_IN,
            )
            layoutParams = LinearLayout.LayoutParams(ui.dpi(15f), ui.dpi(15f)).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            visibility = View.GONE
        }
        timerChip.addView(clockIcon)
        timerChip.addView(ui.hSpacer(6))

        timeText = ui.text(formatMicros(0), Type.HEADLINE, palette.onBackground, bold = true)
            .apply {
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                maxLines = 1
                // 自动缩字号：窄屏上计时器宁可小一点，也不能被截断成"0:0…"。
                setAutoSizeTextTypeUniformWithConfiguration(
                    12, 20, 1, TypedValue.COMPLEX_UNIT_SP,
                )
            }
        timerChip.addView(timeText)

        progressText = ui.text("进度 0", Type.LABEL, palette.onSurfaceMuted)
        errText = ui.text("错误 0", Type.LABEL, palette.onSurfaceMuted)

        top.addView(timerChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(ui.hSpacer(8))
        top.addView(progressText)
        top.addView(ui.hSpacer(8))
        top.addView(errText)
        top.addView(ui.hSpacer(8))
        top.addView(
            ui.iconButton(R.drawable.ic_restart, palette.primary, contentDescription = "重来") {
                host.feedback.uiClick()
                onRestart()
            },
        )
        top.addView(ui.hSpacer(6))
        top.addView(
            ui.iconButton(R.drawable.ic_close, palette.onSurfaceMuted, contentDescription = "退出") {
                host.feedback.uiClick()
                onQuit()
            },
        )

        root.addView(top)

        // --- 棋盘 + 倒计时 ---------------------------------------------------
        grid = GridView(host.activity).apply {
            tapAnimationEnabled = this@GameScreen.tapAnimationEnabled
            this.palette = palette
            // 遮挡恒开：两种模式都有遮挡和 3 秒倒计时，差别只在"能不能点穿"。
            // 早先关掉开关就完全不遮挡，用户明确说这是 bug——他要的是
            // "不强制时点一下可以跳过倒计时"，不是"没有倒计时"。
            covered = true
            onCellTap = { index -> onTap(index) }
        }

        val area = FrameLayout(host.activity)
        area.addView(
            grid,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )

        // 遮挡期间点空白处：不强制时立刻开始；强制时什么都不做，必须等倒计时。
        area.setOnClickListener { if (canStartByTap()) startNow() }

        root.addView(
            area,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )

        refreshBoard()
        // 两种模式都走倒计时。不强制时倒计时只是"可以点穿"，不是不存在。
        armGate()

        return root
    }

    /** 启动倒计时：每秒减一，到 0 自动开始。 */
    private fun armGate() {
        val t = object : Runnable {
            override fun run() {
                if (stopped || started) return
                countdown--
                if (countdown <= 0) {
                    startNow()
                    return
                }
                countdownRing.setProgress(
                    countdown.toFloat() / COUNTDOWN_SECONDS,
                    "$countdown",
                )
                countdownRing.postDelayed(this, 1000)
            }
        }
        gateTicker = t
        countdownRing.postDelayed(t, 1000)
    }

    /** 撤掉遮挡并正式开始计时。倒计时结束和点击遮挡都走这里，保证只开始一次。 */
    private fun startNow() {
        if (started || stopped) return
        started = true
        gateTicker?.let { countdownRing.removeCallbacks(it) }
        gateTicker = null

        // 逐格揭开：先把遮挡撤掉，再让格子内容出现。
        grid.covered = false
        countdownRing.visibility = View.GONE
        clockIcon.visibility = View.VISIBLE

        // 计时从棋盘真正可见的这一刻开始。
        engine.begin()

        val t = object : Runnable {
            override fun run() {
                if (stopped) return
                try {
                    val snap = engine.snapshot()
                    timeText.text = formatMicros(snap.elapsedMicros)
                    if (snap.isRunning) timeText.postDelayed(this, 100)
                } catch (_: Exception) {
                    // 引擎已关闭，停止 tick。
                }
            }
        }
        ticker = t
        timeText.postDelayed(t, 100)
    }

    /**
     * 遮挡期间点一下能不能直接开局。
     *
     * 「开局倒计时」开关的含义（0.6.0 起，与旧版相反）：
     *   开 = 强制：遮挡期间点哪里都不算开始，必须等 3 秒走完；
     *   关 = 不强制：点一下遮挡（格子或空白）立刻开局。
     *
     * 旧版是"开 = 盖住 3 秒但可点穿"，那等于没有强制；用户要的正是这个区分。
     */
    private fun canStartByTap(): Boolean = !countdownEnabled

    /** 给颜色加透明度，用于环的底圈。 */
    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    /** 点按处理：不强制时点一下就是"立刻开始"，开局后只给声音和震动。 */
    private fun onTap(index: Int) {
        if (stopped) return
        // 遮挡期间点格子的处理。
        //
        // 这里必须处理：GridView 的 onTouchEvent 会吃掉 ACTION_DOWN（它要自己
        // 做命中测试），所以外层 FrameLayout 的点击回调在棋盘范围内根本收不到。
        // 早先只在外层挂了 setOnClickListener，导致"点一下立刻开始"只在棋盘
        // 外的空隙里生效，格子上一律无效——倒计时一旦被关掉就再也开不了局。
        if (!started) {
            // 强制模式下这些点击是"无效"而不是"错误"：不扣分、不响、不震，
            // 也不提前开局，只是安静地等倒计时。
            if (canStartByTap()) startNow()
            return
        }
        try {
            val result = engine.tap(index)
            when (result) {
                NativeEngine.TapResult.CORRECT -> host.feedback.correct()
                NativeEngine.TapResult.WRONG -> host.feedback.wrong()
                NativeEngine.TapResult.FINISHED -> host.feedback.correct()
                // 重复点已消除的格子既不算错也不给反馈：慢设备上的双指误触
                // 不该被惩罚，也不该发出声音让玩家以为点对了。
                NativeEngine.TapResult.IGNORED -> return
            }

            val snap = engine.snapshot()
            refreshBoard()
            // 随机模式下数字刚被重新打乱，给一次很短的淡出淡入，否则玩家会以为
            // 界面卡住了——明明点对了，画面却"跳"了一下。
            if (RuleIds.reshuffles(ruleId) && !snap.isFinished) flashReshuffle()
            errText.text = "错误 ${snap.errors}"
            progressText.text = "进度 ${snap.progress}"

            if (snap.isFinished) {
                stop()
                host.feedback.finish()
                onFinished(snap)
            }
        } catch (_: Exception) {
            // 引擎异常不该让界面崩溃。
        }
    }

    /** 随机模式重排后的提示：快速淡一下，说明数字换了位置。 */
    private fun flashReshuffle() {
        grid.animate().cancel()
        grid.alpha = 0.45f
        grid.animate().alpha(1f).setDuration(140L).start()
    }

    private fun refreshBoard() {
        val board = engine.board()
        grid.update(board.size, board.values, board.hidden)
    }

    /** 停止计时与倒计时。离开对局或销毁时必须调用。 */
    fun stop() {
        stopped = true
        gateTicker?.let { countdownRing.removeCallbacks(it) }
        gateTicker = null
        ticker?.let { timeText.removeCallbacks(it) }
        ticker = null
    }

    companion object {
        /** 开局遮挡的倒计时秒数。 */
        const val COUNTDOWN_SECONDS = 3

        /**
         * 微秒 → 纯秒，三位小数（`23.376`）。
         *
         * 不用 `M:SS.mmm`：对局计时几乎不会超过一分钟，加分钟段只是白占宽度，
         * 窄屏上还会被挤成两行。超过一分钟也只是数字变长，不需要换单位。
         */
        fun formatMicros(micros: Long): String {
            return "%.3f".format(micros / 1_000_000.0)
        }

        /** 微秒 → `SS.mmm`（结果页用，超过一分钟时自动带分钟）。 */
        fun formatCompact(micros: Long): String {
            val totalMs = micros / 1000
            val ms = totalMs % 1000
            val totalSec = totalMs / 1000
            return if (totalSec >= 60) {
                "%d:%02d.%03d".format(totalSec / 60, totalSec % 60, ms)
            } else {
                "%d.%03d".format(totalSec, ms)
            }
        }
    }
}
