package com.example.schulte.ui.screen

import android.graphics.PorterDuff
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.example.schulte.R
import com.example.schulte.app.AppHost
import com.example.schulte.engine.GridSizes
import com.example.schulte.engine.NativeEngine
import com.example.schulte.engine.RuleIds
import com.example.schulte.engine.ShuffleIds
import com.example.schulte.ui.component.ShufflePicker
import com.example.schulte.ui.component.SizePicker
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Type

/**
 * 首页：选尺寸、选模式、开始、看统计、进配色。
 *
 * 所有字号都取自 [Type]，不再有本页专属的魔法数字。
 */
object HomeScreen {

    fun build(
        host: AppHost,
        size: Int,
        ruleId: String,
        shuffle: String,
        onSize: (Int) -> Unit,
        onRule: (String) -> Unit,
        onShuffle: (String) -> Unit,
        onStart: () -> Unit,
        onTheme: () -> Unit,
        onHistory: () -> Unit,
    ): View {
        val ui = host.ui
        val palette = host.palette

        val scroll = ScrollView(host.activity)
        val col = ui.column()
        col.setPadding(ui.dpi(20f), ui.dpi(20f), ui.dpi(20f), ui.dpi(24f))
        scroll.addView(col)

        // 标题行：左边标题，右上角一个自绘的配色图标。
        val header = ui.row()
        val titles = ui.column()
        titles.addView(ui.text("舒尔特方格", Type.DISPLAY, palette.onBackground, bold = true))
        titles.addView(ui.spacer(4))
        titles.addView(ui.text("Rust 引擎 · 全离线", Type.CAPTION, palette.onSurfaceMuted))
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(
            ui.iconButton(R.drawable.ic_history, palette.primary, sizeDp = 42,
                contentDescription = "今日记录") {
                host.feedback.uiClick()
                onHistory()
            },
        )
        header.addView(ui.hSpacer(8))
        header.addView(
            ui.iconButton(R.drawable.ic_palette, palette.primary, sizeDp = 42,
                contentDescription = "外观与配色") {
                host.feedback.uiClick()
                onTheme()
            },
        )
        col.addView(header)
        col.addView(ui.spacer(22))

        // --- 尺寸（独立组件）-----------------------------------------------
        col.addView(SizePicker.card(host, size, onSize))
        col.addView(ui.spacer(18))

        // --- 模式 ---------------------------------------------------------
        col.addView(ui.label("模式"))
        col.addView(ui.spacer(8))
        // 「隐藏」是随机模式的进阶项：点过就消失，比随机更难。它不是给新手的，
        // 所以默认藏起来——没选随机模式时列表里看不到它。
        val randomActive = ruleId == RuleIds.RANDOM || ruleId == RuleIds.RANDOM_DESCENDING
        // 当前就选着隐藏时也要显示，否则选中它的那一刻列表里就找不到它了，
        // 用户既看不到自己选了什么，也点不回去。
        val showHidden = randomActive || ruleId == RuleIds.HIDDEN
        for (rule in RuleIds.ALL) {
            if (rule == RuleIds.HIDDEN && !showHidden) continue
            val row = ui.selectableRow(
                titleText = ruleLabel(rule),
                subtitle = ruleHint(rule),
                swatchColor = null,
                selected = rule == ruleId,
            ) {
                host.feedback.uiClick()
                onRule(rule)
            }
            col.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = ui.dpi(8f) },
            )
        }
        col.addView(ui.spacer(6))

        // --- 随机模式（独立组件）-------------------------------------------
        col.addView(ShufflePicker.card(host, shuffle, onShuffle))
        col.addView(ui.spacer(18))

        col.addView(
            ui.wideButton("开始", filled = true) {
                host.feedback.uiClick()
                onStart()
            },
        )
        col.addView(ui.spacer(12))

        // --- 开局倒计时开关 -----------------------------------------------
        // 放在「开始」正下方，因为它直接影响按下去之后发生什么。
        // 关掉 = 棋盘立刻亮、立刻起表，不等那 3 秒。
        //
        // 切换只就地刷新这一块，不重建页面：整页重建会把滚动位置弹回顶部，
        // 而开关正好在页面中部，用户会看到界面"跳一下"。
        val gateHint = ui.caption(gateHintText(host.theme.countdownEnabled))
        lateinit var gateChip: android.widget.Button
        val syncGate = {
            val on = host.theme.countdownEnabled
            gateHint.text = gateHintText(on)
            gateChip.text = if (on) "开" else "关"
            gateChip.setTextColor(if (on) palette.onPrimary else palette.onSurface)
            gateChip.background = if (on) {
                ThemeApplier.cardBackground(palette.primary, 20f, host.activity)
            } else {
                ThemeApplier.outlinedBackground(palette.surface, palette.divider, 20f, 1f, host.activity)
            }
        }
        val toggle = {
            host.feedback.uiClick()
            host.theme.countdownEnabled = !host.theme.countdownEnabled
            syncGate()
        }
        val gate = ui.row().apply {
            background = ThemeApplier.cardBackground(palette.surface, 12f, host.activity)
            val padH = ui.dpi(14f)
            val padV = ui.dpi(10f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            setOnClickListener { toggle() }
        }
        gate.addView(
            ui.column().apply {
                addView(ui.text("开局倒计时", Type.BODY, palette.onSurface, bold = true))
                addView(ui.spacer(2))
                addView(gateHint)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        gateChip = ui.chip(if (host.theme.countdownEnabled) "开" else "关",
            selected = host.theme.countdownEnabled) { toggle() }
        gate.addView(gateChip)
        syncGate()
        col.addView(gate)
        col.addView(ui.spacer(18))

        // --- 点击动画开关 --------------------------------------------------
        // 和上面那个开关同构：就地刷新，不重建页面。
        val tapHint = ui.caption(tapHintText(host.theme.tapAnimationEnabled))
        lateinit var tapChip: android.widget.Button
        val syncTap = {
            val on = host.theme.tapAnimationEnabled
            tapHint.text = tapHintText(on)
            tapChip.text = if (on) "开" else "关"
            tapChip.setTextColor(if (on) palette.onPrimary else palette.onSurface)
            tapChip.background = if (on) {
                ThemeApplier.cardBackground(palette.primary, 20f, host.activity)
            } else {
                ThemeApplier.outlinedBackground(palette.surface, palette.divider, 20f, 1f, host.activity)
            }
        }
        val toggleTap = {
            host.feedback.uiClick()
            host.theme.tapAnimationEnabled = !host.theme.tapAnimationEnabled
            syncTap()
        }
        val tapRow = ui.row().apply {
            background = ThemeApplier.cardBackground(palette.surface, 12f, host.activity)
            val padH = ui.dpi(14f)
            val padV = ui.dpi(10f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleTap() }
        }
        tapRow.addView(
            ui.column().apply {
                addView(ui.text("点击动画", Type.BODY, palette.onSurface, bold = true))
                addView(ui.spacer(2))
                addView(tapHint)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        tapChip = ui.chip(if (host.theme.tapAnimationEnabled) "开" else "关",
            selected = host.theme.tapAnimationEnabled) { toggleTap() }
        tapRow.addView(tapChip)
        syncTap()
        col.addView(tapRow)
        col.addView(ui.spacer(18))

        // --- 统计 ---------------------------------------------------------
        val stats = host.repo.todayStats(ruleId, size, shuffle)
        val card = ui.card()
        card.addView(ui.text("今日", Type.LABEL, palette.onSurfaceMuted))
        card.addView(ui.spacer(10))
        card.addView(
            statTriple(
                host,
                listOf(
                    "局数" to stats.todayCount.toString(),
                    "最佳" to (stats.todayBest?.let { GameScreen.formatCompact(it) } ?: "—"),
                    "平均" to (stats.todayAvg?.let { GameScreen.formatCompact(it) } ?: "—"),
                ),
            ),
        )
        card.addView(ui.spacer(12))
        card.addView(
            ui.text(
                "累计 ${host.repo.historyCount()} 局 · 引擎 v${NativeEngine.version()}",
                Type.CAPTION,
                palette.onSurfaceMuted,
            ),
        )
        col.addView(card)
        col.addView(ui.spacer(14))

        return scroll
    }

    /** 三列统计：每列上面数字、下面标签。 */
    private fun statTriple(host: AppHost, items: List<Pair<String, String>>): LinearLayout {
        val ui = host.ui
        val row = ui.row()
        for ((label, value) in items) {
            val cell = ui.column().apply {
                addView(ui.centered(value, Type.HEADLINE, host.palette.onBackground, bold = true))
                addView(ui.spacer(4))
                addView(ui.centered(label, Type.CAPTION, host.palette.onSurfaceMuted))
            }
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return row
    }

    /**
     * 开关的新含义（与旧版相反）：
     *   开 = 强制：遮挡期间点格子不算开始，必须等倒计时走完；
     *   关 = 不强制：点一下遮挡就直接开局。
     */
    private fun tapHintText(on: Boolean): String =
        if (on) "点格子有涟漪反馈" else "关闭后只靠声音和震动"

    private fun gateHintText(on: Boolean): String =
        if (on) "强制：3 秒走完才开局，点遮挡无效"
        else "不强制：点一下遮挡就跳过倒计时"

    fun ruleLabel(rule: String): String = when (rule) {
        RuleIds.ASCENDING -> "升序"
        RuleIds.DESCENDING -> "降序"
        RuleIds.ALTERNATING -> "交替"
        RuleIds.HIDDEN -> "隐藏"
        RuleIds.BLIND -> "盲点"
        RuleIds.RANDOM -> "随机"
        RuleIds.RANDOM_DESCENDING -> "随机倒序"
        else -> rule
    }

    private fun ruleHint(rule: String): String = when (rule) {
        RuleIds.ASCENDING -> "从 1 找到 N"
        RuleIds.DESCENDING -> "从 N 倒着找到 1"
        RuleIds.ALTERNATING -> "1 → N → 2 → N-1，两头夹"
        RuleIds.HIDDEN -> "点过就消失，靠记忆"
        RuleIds.BLIND -> "倒计时里记住，开始后全隐"
        RuleIds.RANDOM -> "每点对一个就打乱棋盘，正序找"
        RuleIds.RANDOM_DESCENDING -> "每点对一个就打乱棋盘，倒序找"
        else -> ""
    }
}
