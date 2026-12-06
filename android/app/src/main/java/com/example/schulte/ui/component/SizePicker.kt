package com.example.schulte.ui.component

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.example.schulte.app.AppHost
import com.example.schulte.engine.GridSizes
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.Type

/**
 * 「网格尺寸」组件。
 *
 * 8 个尺寸（3×3 … 10×10）收进这一件里，首页不再散落一片按钮。组件只做两件事：
 * 画一排选项、把点到的值交回去；状态由宿主持有，换主题重建视图不会丢。
 *
 * 排版规则：每行最后一个不加右边距。早先每个按钮都带 margin，末列多出一截
 * 空隙，整块右边看着缺一块、和上面对不齐。
 */
object SizePicker {

    private const val PER_ROW = 4

    fun card(
        host: AppHost,
        current: Int,
        onPick: (Int) -> Unit,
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
            ui.text("网格尺寸", Type.BODY, palette.onSurface, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        head.addView(ui.text("${current}×${current}", Type.LABEL, palette.primary, bold = true))
        card.addView(head)
        card.addView(ui.spacer(12))

        val rows = GridSizes.ALL.chunked(PER_ROW)
        for ((rowIndex, chunk) in rows.withIndex()) {
            val row = ui.row()
            for ((i, size) in chunk.withIndex()) {
                row.addView(
                    ui.chip("${size}×${size}", selected = size == current) {
                        if (size != current) {
                            host.feedback.uiClick()
                            onPick(size)
                        }
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (i < chunk.lastIndex) marginEnd = ui.dpi(8f) },
                )
            }
            // 末行不满时用等宽占位补齐，保证所有行按钮宽度一致。
            for (i in chunk.size until PER_ROW) {
                row.addView(
                    View(host.activity),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (i < PER_ROW - 1) marginEnd = ui.dpi(8f) },
                )
            }
            card.addView(row)
            if (rowIndex < rows.lastIndex) card.addView(ui.spacer(8))
        }

        return card
    }
}
