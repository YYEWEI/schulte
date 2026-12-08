package com.example.schulte.ui.screen

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.example.schulte.R
import com.example.schulte.app.AppHost
import com.example.schulte.app.RunResult
import com.example.schulte.ui.ChartView
import com.example.schulte.ui.GridView
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Type

/**
 * 结果页：成绩、与最佳的对比、逐步曲线、今日统计、回放。
 *
 * 布局参照常见的舒尔特训练应用：上面一行"难度 / 时间 / 反应时间 / 错误"，
 * 中间是"最佳 → 本局"的对比，下面是双轴曲线（柱=单步反应，线=累计用时），
 * 底部是今日统计与操作按钮。
 */
object ResultScreen {

    fun build(
        host: AppHost,
        result: RunResult,
        onAgain: () -> Unit,
        onHome: () -> Unit,
        onShare: () -> Unit,
        onExport: () -> Unit,
        onHistory: () -> Unit,
    ): View {
        val ui = host.ui
        val palette = host.palette

        val scroll = ScrollView(host.activity)
        val col = ui.column()
        col.setPadding(ui.dpi(20f), ui.dpi(18f), ui.dpi(20f), ui.dpi(24f))
        scroll.addView(col)

        // 回放控件先建好，因为右上角的两个图标要引用它。
        val replay = ReplayPanel(host, result)

        // 标题行：标题真正居中，右侧图标组叠在上面。
        //
        // 早先用「左侧占位 + 权重」的写法，右侧图标一多（回放/关闭/记录三个），
        // 占位就得跟着变宽，标题被挤得越来越偏。改成 FrameLayout 后标题居中与
        // 右侧图标数量彻底解耦。
        val header = android.widget.FrameLayout(host.activity)
        header.addView(
            ui.centered("成绩", Type.TITLE, palette.onBackground, bold = true),
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        val actions = ui.row().apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        if (result.tapOrder.isNotEmpty()) {
            actions.addView(
                ui.iconButton(R.drawable.ic_play, palette.primary, sizeDp = ICON_DP,
                    contentDescription = "回放本局") {
                    host.feedback.uiClick()
                    replay.toggle()
                },
            )
            actions.addView(ui.hSpacer(6))
            actions.addView(
                ui.iconButton(R.drawable.ic_close, palette.onSurfaceMuted, sizeDp = ICON_DP,
                    contentDescription = "关闭回放") {
                    host.feedback.uiClick()
                    replay.hide()
                },
            )
            actions.addView(ui.hSpacer(6))
        }
        actions.addView(
            ui.iconButton(R.drawable.ic_history, palette.primary, sizeDp = ICON_DP,
                contentDescription = "今日记录") {
                host.feedback.uiClick()
                onHistory()
            },
        )
        header.addView(
            actions,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL,
            ),
        )
        col.addView(header)
        col.addView(ui.spacer(12))

        // 回放棋盘就贴在标题行下面：点右上角图标才出现，出现即开始播放。
        col.addView(replay.view)
        col.addView(replay.spacer)

        // --- 四项主数据 ---------------------------------------------------
        val main = ui.card()
        main.addView(
            statPair(
                host,
                "难度" to "${result.size}×${result.size}",
                "时间" to GameScreen.formatCompact(result.elapsedMicros),
            ),
        )
        main.addView(ui.spacer(14))
        main.addView(
            statPair(
                host,
                "反应时间" to "%.3f".format(result.averageMicros / 1_000_000.0),
                "错误" to "${result.errors}",
            ),
        )
        col.addView(main)
        col.addView(ui.spacer(14))

        // --- 与最佳对比 ---------------------------------------------------
        col.addView(bestComparison(host, result))
        col.addView(ui.spacer(16))

        // --- 曲线 ---------------------------------------------------------
        if (result.steps.size >= 2) {
            val chart = ChartView(host.activity).apply {
                this.palette = palette
                setSteps(result.steps)
            }
            col.addView(chart, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
            col.addView(ui.spacer(6))
            col.addView(
                legendRow(host),
            )
            col.addView(ui.spacer(16))
        }

        // --- 今日统计 -----------------------------------------------------
        val today = ui.card()
        today.addView(ui.text("今日统计", Type.LABEL, palette.onSurfaceMuted))
        today.addView(ui.spacer(10))
        val row = ui.row()
        for ((label, value) in listOf(
            "局数" to result.today.todayCount.toString(),
            "最佳" to (result.today.todayBest?.let { GameScreen.formatCompact(it) } ?: "—"),
            "平均" to (result.today.todayAvg?.let { GameScreen.formatCompact(it) } ?: "—"),
        )) {
            val cell = ui.column().apply {
                addView(ui.centered(value, Type.HEADLINE, palette.onBackground, bold = true))
                addView(ui.spacer(4))
                addView(ui.centered(label, Type.CAPTION, palette.onSurfaceMuted))
            }
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        today.addView(row)
        col.addView(today)
        col.addView(ui.spacer(16))

        // --- 回放 ---------------------------------------------------------
        // 棋盘本身放在标题行下面（见上面 replay.view），这里不再重复放播放控件。

        // --- 操作 ---------------------------------------------------------
        col.addView(
            ui.wideButton("再来一局", filled = true) {
                host.feedback.uiClick()
                onAgain()
            },
        )
        col.addView(ui.spacer(8))

        // 分享与导出并排：两者都是"把成绩带出去"，但去向不同，
        // 分享给聊天软件、导出成文件存档，所以分开给。
        val shareRow = ui.row()
        shareRow.addView(
            ui.chip("分享本局", selected = false) {
                host.feedback.uiClick()
                onShare()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = ui.dpi(8f) },
        )
        shareRow.addView(
            ui.chip("导出全部成绩", selected = false) {
                host.feedback.uiClick()
                onExport()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        col.addView(shareRow)
        col.addView(ui.spacer(10))

        col.addView(
            ui.wideButton("回首页", filled = false) {
                host.feedback.uiClick()
                onHome()
            },
        )

        return scroll
    }

    /** 分享用的一小段可读文本。只用内存里已有的数据，不去解析存档。 */
    fun shareText(result: RunResult): String = buildString {
        append("舒尔特方格 · ")
        append(HomeScreen.ruleLabel(result.ruleId))
        append(" ")
        append(result.size)
        append("×")
        append(result.size)
        append("\n用时 ")
        append(GameScreen.formatCompact(result.elapsedMicros))
        append("s · 错误 ")
        append(result.errors)
        append(" · 平均每格 ")
        append("%.3f".format(result.averageMicros / 1_000_000.0))
        append("s\n")
        val prev = result.previousBest
        if (prev == null) {
            append("首次记录")
        } else if (result.isNewBest) {
            append("刷新个人最佳（原 ")
            append(GameScreen.formatCompact(prev))
            append("s）")
        } else {
            append("个人最佳 ")
            append(GameScreen.formatCompact(prev))
            append("s")
        }
        append("\n今日 ")
        append(result.today.todayCount)
        append(" 局")
        result.today.todayBest?.let {
            append(" · 今日最佳 ")
            append(GameScreen.formatCompact(it))
            append("s")
        }
    }

    // --- 组件 ---------------------------------------------------------------

    private fun statPair(
        host: AppHost,
        left: Pair<String, String>,
        right: Pair<String, String>,
    ): LinearLayout {
        val ui = host.ui
        val row = ui.row()
        for ((label, value) in listOf(left, right)) {
            val cell = ui.row()
            cell.addView(ui.text(label, Type.BODY, host.palette.onSurfaceMuted))
            cell.addView(ui.hSpacer(10))
            cell.addView(
                ui.text(value, Type.HEADLINE, host.palette.onBackground, bold = true),
            )
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    /**
     * "最佳 → 本局 → 差值"。
     *
     * 没有历史最佳时显示"首次记录"，而不是编一个 0 出来对比。
     */
    private fun bestComparison(host: AppHost, result: RunResult): LinearLayout {
        val ui = host.ui
        val palette = host.palette
        val row = ui.row()

        row.addView(ui.text("时间", Type.BODY, palette.onSurfaceMuted))
        row.addView(ui.hSpacer(8))
        row.addView(
            ui.text("最佳", Type.CAPTION, palette.onPrimary).apply {
                background = ThemeApplier.cardBackground(palette.primary, 6f, host.activity)
                setPadding(ui.dpi(6f), ui.dpi(2f), ui.dpi(6f), ui.dpi(2f))
            },
        )
        row.addView(ui.hSpacer(8))

        val prev = result.previousBest
        if (prev == null) {
            row.addView(
                ui.text("首次记录", Type.HEADLINE, palette.onBackground, bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        } else {
            row.addView(ui.text(GameScreen.formatCompact(prev), Type.HEADLINE, palette.onSurface))
            row.addView(ui.hSpacer(6))
            row.addView(ui.text("›", Type.HEADLINE, palette.onSurfaceMuted))
            row.addView(ui.hSpacer(6))
            row.addView(
                ui.text(
                    GameScreen.formatCompact(result.elapsedMicros),
                    Type.HEADLINE,
                    if (result.isNewBest) palette.primary else palette.onBackground,
                    bold = true,
                ),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )

            val delta = result.deltaVsBest
            if (delta != null && delta != 0L) {
                val faster = delta < 0
                val text = if (faster) {
                    "%.3f ↑".format(-delta / 1_000_000.0)
                } else {
                    "%.3f ↓".format(delta / 1_000_000.0)
                }
                row.addView(
                    ui.text(
                        text,
                        Type.BODY,
                        if (faster) palette.primary else palette.onSurfaceMuted,
                        bold = faster,
                    ),
                )
            }
        }
        return row
    }

    private fun legendRow(host: AppHost): LinearLayout {
        val ui = host.ui
        val row = ui.row()
        row.addView(dot(host, host.palette.secondary))
        row.addView(ui.hSpacer(6))
        row.addView(ui.text("单步反应(ms)", Type.CAPTION, host.palette.onSurfaceMuted))
        row.addView(ui.hSpacer(16))
        row.addView(dot(host, host.palette.primary))
        row.addView(ui.hSpacer(6))
        row.addView(ui.text("累计用时(s)", Type.CAPTION, host.palette.onSurfaceMuted))
        return row
    }

    private fun dot(host: AppHost, color: Int): View {
        val ui = host.ui
        return View(host.activity).apply {
            background = ThemeApplier.cardBackground(color, 4f, host.activity)
            layoutParams = LinearLayout.LayoutParams(ui.dpi(10f), ui.dpi(10f))
        }
    }

    /**
     * 回放面板：一个棋盘 + 播放/停止的状态机。
     *
     * 回放用的是本局真实点按顺序（引擎记录的 tap_order），不是按规则重算的——
     * 后者等于把规则逻辑复制一份到 UI 里，两边迟早对不上。
     *
     * 控件在右上角的图标里，这里只负责"棋盘什么时候可见、高亮走到哪一格"。
     */
    private class ReplayPanel(private val host: AppHost, private val result: RunResult) {

        private val ui = host.ui
        private val grid: GridView = GridView(host.activity).apply {
            palette = host.palette
        }

        private val holder: LinearLayout = LinearLayout(host.activity).apply {
            gravity = Gravity.CENTER
            addView(
                grid,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            visibility = View.GONE
        }

        /** 放进页面里的视图。 */
        val view: View get() = holder

        /** 棋盘显示时才占高度，隐藏时不留空白。 */
        private val gap: View = ui.spacer(14).apply { visibility = View.GONE }

        /** 与棋盘同进同出的间距。 */
        val spacer: View get() = gap

        private var playing = false
        private var token = 0

        init {
            // 回放时所有数字都保持可见：回放是"重放过程"，要让用户看清点到了哪，
            // 所以用高亮当前格来表示，而不是把已点过的格子抹掉。
            grid.update(result.size, result.boardValues, BooleanArray(result.boardValues.size))
        }

        fun toggle() {
            if (playing) stop() else start()
        }

        /** 显示并从头播放。 */
        fun start() {
            playing = true
            val myToken = ++token
            holder.visibility = View.VISIBLE
            gap.visibility = View.VISIBLE
            grid.setHighlight(-1)

            // 总时长压到最多 6 秒：一局 40 秒的回放没人愿意等。
            val total = result.steps.lastOrNull()?.coerceAtLeast(1) ?: 1
            val scale = if (total > 6_000_000) 6_000_000.0 / total else 1.0

            var prev = 0L
            result.tapOrder.forEachIndexed { i, cell ->
                val stepAt = result.steps.getOrNull(i) ?: total
                val delay = ((stepAt - prev) * scale).toLong().coerceIn(16L, 2_000L)
                prev = stepAt
                grid.postDelayed({
                    if (!playing || token != myToken) return@postDelayed
                    grid.setHighlight(cell)
                    host.feedback.correct()
                }, delay)
            }
            // 回放结束后清掉高亮，方便再看一次。
            grid.postDelayed({
                if (!playing || token != myToken) return@postDelayed
                grid.setHighlight(-1)
                playing = false
            }, ((total * scale).toLong() + 600L))
        }

        /** 停止播放但保留棋盘（"显示"态）。 */
        fun stop() {
            playing = false
            token++
            // 置标志 + token 自增后，消息队列里残留的回调会在执行时自行
            // 短路（见 start() 里的 token 校验），不会误绘制或误发声。
            // 本项目的 android.jar 仅有 View.removeCallbacks(Runnable)，
            // 没有 removeCallbacksAndMessages，故不在这里批量移除。
        }

        /** 停止并收起棋盘（"关闭"态）。 */
        fun hide() {
            stop()
            grid.setHighlight(-1)
            holder.visibility = View.GONE
            gap.visibility = View.GONE
        }
    }

    /** 标题行右侧图标边长（dp）。 */
    private const val ICON_DP = 36
}
