package com.example.schulte.ui.screen

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.example.schulte.app.AppHost
import com.example.schulte.data.ResultRepository
import com.example.schulte.engine.RuleIds
import com.example.schulte.engine.ShuffleIds
import com.example.schulte.ui.Type
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 历史记录页。
 *
 * 数据来自引擎导出的 CSV（见 `ResultRepository.history()`），列定义和行序都在
 * Rust 侧，这里只负责把字段排成看得懂的样子。
 *
 * 分两段：「今日」和「更早」。今日段带局数/最佳/平均，和结果页口径一致。
 */
object HistoryScreen {

    fun build(
        host: AppHost,
        onBack: () -> Unit,
        onImport: () -> Unit,
    ): View {
        val ui = host.ui
        val palette = host.palette
        val rows = host.repo.history()

        val scroll = ScrollView(host.activity)
        val col = ui.column()
        col.setPadding(ui.dpi(20f), ui.dpi(18f), ui.dpi(20f), ui.dpi(24f))
        scroll.addView(col)

        col.addView(ui.centered("记录", Type.TITLE, palette.onBackground, bold = true))
        col.addView(ui.spacer(4))
        col.addView(ui.centered("共 ${rows.size} 局", Type.CAPTION, palette.onSurfaceMuted))
        col.addView(ui.spacer(14))

        // 导入入口放在最上面：用户来历史页多半是"想补数据"或"想看看"，
        // 补数据的动作不该被几十行记录挤到页面最底部。
        col.addView(importCard(host, onImport))
        col.addView(ui.spacer(16))

        if (rows.isEmpty()) {
            col.addView(ui.spacer(24))
            col.addView(ui.centered("还没有记录", Type.BODY, palette.onSurfaceMuted))
            col.addView(ui.spacer(8))
            col.addView(ui.centered("完成一局后这里会出现成绩", Type.CAPTION, palette.onSurfaceMuted))
            col.addView(ui.spacer(8))
            col.addView(ui.centered("也可以从 CSV 导入以前的记录", Type.CAPTION, palette.onSurfaceMuted))
        } else {
            // 今日窗口用与统计一致的本地时区定义。
            val (dayStart, _) = ResultRepository.dayWindow(System.currentTimeMillis())
            val today = rows.filter { it.recordedAtMs >= dayStart }
            val earlier = rows.filter { it.recordedAtMs < dayStart }

            if (today.isNotEmpty()) {
                // 今日按 (模式 + 尺寸 + 打乱强度) 分组。
                //
                // 原来是把今天所有成绩倒进一个桶里算最佳/平均，于是 3×3 的
                // 4 秒和 6×6 的 50 秒被平均成一个毫无意义的数——用户看到的
                // "今日平均 38.908" 就是这么来的。难度不同的局不能混算。
                for (group in groupByMode(today)) {
                    col.addView(sectionHeader(host, group))
                    col.addView(ui.spacer(8))
                    for (row in group.rows) col.addView(rowView(host, row), rowParams(host))
                    col.addView(ui.spacer(18))
                }
            }

            if (earlier.isNotEmpty()) {
                col.addView(ui.label("更早"))
                col.addView(ui.spacer(8))
                for (row in earlier.take(MAX_EARLIER)) col.addView(rowView(host, row), rowParams(host))
                if (earlier.size > MAX_EARLIER) {
                    col.addView(ui.spacer(8))
                    col.addView(
                        ui.caption("只显示最近 $MAX_EARLIER 局，完整记录请用「导出全部成绩」"),
                    )
                }
            }
        }

        col.addView(ui.spacer(20))
        col.addView(
            ui.wideButton("返回", filled = false) {
                host.feedback.uiClick()
                onBack()
            },
        )

        return scroll
    }

    /** 一组同模式同尺寸同强度的成绩。 */
    private class Group(
        val ruleId: String,
        val size: Int,
        val shuffleId: String,
        val rows: List<ResultRepository.RunRow>,
    )

    /**
     * 把成绩按 (模式, 尺寸, 打乱强度) 分组，组内按时间倒序。
     *
     * 组间按"最近一局的时间"排序，刚玩过的模式排在最前面——用户来历史页
     * 通常是想看自己刚才那一局。
     */
    private fun groupByMode(rows: List<ResultRepository.RunRow>): List<Group> =
        rows.groupBy { Triple(it.ruleId, it.size, it.shuffleId) }
            .map { (key, list) ->
                Group(key.first, key.second, key.third, list.sortedByDescending { it.recordedAtMs })
            }
            .sortedByDescending { g -> g.rows.maxOf { it.recordedAtMs } }

    /** 组标题：模式 + 尺寸 + 强度，下面一行是局数 / 最佳 / 平均。 */
    private fun sectionHeader(host: AppHost, group: Group): LinearLayout {
        val ui = host.ui
        val rows = group.rows
        val card = ui.card()
        val title = buildString {
            append(HomeScreen.ruleLabel(group.ruleId))
            append(' ')
            append(group.size)
            append('×')
            append(group.size)
            // 强度也参与分组，所以标题里必须写出来，否则两个同名标题会
            // 并排出现、看不出区别。
            append(" · ")
            append(if (group.shuffleId == ShuffleIds.EASY) "简单" else "普通")
        }
        card.addView(ui.text(title, Type.LABEL, host.palette.onBackground, bold = true))
        card.addView(ui.spacer(4))
        card.addView(
            ui.text("今日 ${rows.size} 局", Type.CAPTION, host.palette.onSurfaceMuted),
        )
        card.addView(ui.spacer(10))
        val best = rows.minOfOrNull { it.elapsedMicros }
        val avg = rows.map { it.elapsedMicros }.average().toLong()
        val row = ui.row()
        for ((label, value) in listOf(
            "最佳" to (best?.let { GameScreen.formatCompact(it) } ?: "—"),
            "平均" to GameScreen.formatCompact(avg),
            "错误" to rows.sumOf { it.errors }.toString(),
        )) {
            val cell = ui.column().apply {
                addView(ui.centered(value, Type.HEADLINE, host.palette.onBackground, bold = true))
                addView(ui.spacer(4))
                addView(ui.centered(label, Type.CAPTION, host.palette.onSurfaceMuted))
            }
            row.addView(cell, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        card.addView(row)
        return card
    }

    private fun rowView(host: AppHost, row: ResultRepository.RunRow): LinearLayout {
        val ui = host.ui
        val palette = host.palette

        val card = ui.row()
        card.setPadding(ui.dpi(14f), ui.dpi(12f), ui.dpi(14f), ui.dpi(12f))
        card.background = com.example.schulte.ui.ThemeApplier.cardBackground(
            palette.surface, 12f, host.activity,
        )

        val left = ui.column()
        left.addView(
            ui.text(
                "${HomeScreen.ruleLabel(row.ruleId)} ${row.size}×${row.size}",
                Type.BODY,
                palette.onBackground,
                bold = true,
            ),
        )
        left.addView(ui.spacer(2))
        left.addView(
            ui.text(
                "${formatTime(row.recordedAtMs)} · 错误 ${row.errors}",
                Type.CAPTION,
                palette.onSurfaceMuted,
            ),
        )
        card.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        card.addView(
            ui.text(
                GameScreen.formatCompact(row.elapsedMicros),
                Type.HEADLINE,
                palette.primary,
                bold = true,
            ),
        )
        return card
    }

    /** "从 CSV 导入"卡片：整行可点，和首页的历史卡片同一套视觉。 */
    private fun importCard(host: AppHost, onImport: () -> Unit): LinearLayout {
        val ui = host.ui
        val palette = host.palette
        val row = ui.row().apply {
            background = com.example.schulte.ui.ThemeApplier.cardBackground(
                palette.surface, 12f, host.activity,
            )
            val padH = ui.dpi(14f)
            val padV = ui.dpi(12f)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            contentDescription = "从 CSV 导入历史记录"
            setOnClickListener {
                host.feedback.uiClick()
                onImport()
            }
        }
        row.addView(
            android.widget.ImageView(host.activity).apply {
                setImageResource(com.example.schulte.R.drawable.ic_history)
                setColorFilter(palette.primary, android.graphics.PorterDuff.Mode.SRC_IN)
                layoutParams = LinearLayout.LayoutParams(ui.dpi(22f), ui.dpi(22f))
            },
        )
        row.addView(ui.hSpacer(12))
        row.addView(
            ui.column().apply {
                addView(ui.text("从 CSV 导入", Type.BODY, palette.onSurface, bold = true))
                addView(ui.spacer(2))
                addView(ui.caption("选一个导出的成绩文件，合并进当前记录"))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        row.addView(ui.text("›", Type.TITLE, palette.onSurfaceMuted))
        return row
    }

    private fun rowParams(host: AppHost): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = host.dpi(8f) }

    private fun formatTime(epochMs: Long): String {
        if (epochMs <= 0) return "时间未知"
        return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
    }

    /** 更早的记录只显示这么多，避免一页塞几百条。 */
    private const val MAX_EARLIER = 60
}
