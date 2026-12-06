package com.example.schulte.ui.component

import android.view.ViewGroup
import android.widget.LinearLayout
import com.example.schulte.app.AppHost
import com.example.schulte.engine.ShuffleIds
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Type

/**
 * 「随机模式」组件：选择数字怎么铺。
 *
 * 这是**棋盘属性**，和「模式」正交——模式决定按什么顺序点（升序/降序/…），
 * 随机只决定数字摆在哪里。所以它有自己的卡片，不塞进模式列表。
 *
 * 注意与 `RuleIds.RANDOM` 区分：那是"按屏幕给的随机顺序点"，是一种玩法；
 * 这里是"数字铺得更散还是更聚"，两种可以同时用。
 */
object ShufflePicker {

    fun card(
        host: AppHost,
        current: String,
        onPick: (String) -> Unit,
    ): LinearLayout {
        val ui = host.ui
        val palette = host.palette

        val card = ui.column().apply {
            background = ThemeApplier.cardBackground(palette.surface, 14f, host.activity)
            val p = ui.dpi(16f)
            setPadding(p, p, p, p)
        }

        val head = ui.row()
        head.addView(
            ui.text("随机模式", Type.BODY, palette.onSurface, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        head.addView(ui.text(label(current), Type.LABEL, palette.primary, bold = true))
        card.addView(head)

        card.addView(ui.spacer(12))

        val row = ui.row()
        for ((i, id) in ShuffleIds.ALL.withIndex()) {
            row.addView(
                ui.chip(label(id), selected = id == current) {
                    if (id != current) {
                        host.feedback.uiClick()
                        onPick(id)
                    }
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { if (i < ShuffleIds.ALL.lastIndex) marginEnd = ui.dpi(8f) },
            )
        }
        card.addView(row)

        card.addView(ui.spacer(10))
        card.addView(ui.caption(hint(current)))
        return card
    }

    fun label(id: String): String = when (id) {
        ShuffleIds.EASY -> "简单"
        else -> "普通"
    }

    fun hint(id: String): String = when (id) {
        ShuffleIds.EASY -> "数字离原位不超过一行，先熟悉位置"
        else -> "完整打乱，数字可能在任何位置"
    }

    /**
     * 把任意来源的 id 收敛到合法集合内。
     *
     * prefs 里的值可能来自更早的版本或被手工改过，传进引擎前必须过这一道，
     * 否则 Rust 侧会拿到不认识的字符串。
     */
    fun sanitize(id: String?): String =
        if (id != null && id in ShuffleIds.ALL) id else ShuffleIds.NORMAL
}
