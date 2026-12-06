package com.example.schulte.ui.screen

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import com.example.schulte.app.AppHost
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.ThemeApplier
import com.example.schulte.ui.ThemePreset
import com.example.schulte.ui.ThemeSpec
import com.example.schulte.ui.Type

/**
 * 外观与配色。
 *
 * 三种调节方式，从粗到细：
 *  1. 预设色板（一键换整套）；
 *  2. 主色滑块（色相/饱和/明度，实时预览）；
 *  3. 十六进制输入（精确到单个槽位，高级用户用）。
 *
 * 所有改动都走同一个 [ThemeSpec]，界面只负责把它交给宿主保存并重绘。
 */
object ThemeScreen {

    fun build(
        host: AppHost,
        spec: ThemeSpec,
        /** 当前单独指定的桌面图标；`null` 表示跟随主色。 */
        selectedIcon: ThemePreset?,
        onSpec: (ThemeSpec) -> Unit,
        /** 单独指定图标；传 `null` 表示回到跟随主色。 */
        onIconPreset: (ThemePreset?) -> Unit,
        onBack: () -> Unit,
    ): android.view.View {
        val ui = host.ui
        val palette = host.palette

        val scroll = ScrollView(host.activity)
        val col = ui.column()
        col.setPadding(ui.dpi(20f), ui.dpi(18f), ui.dpi(20f), ui.dpi(24f))
        scroll.addView(col)

        col.addView(ui.centered("外观与配色", Type.TITLE, palette.onBackground, bold = true))
        col.addView(ui.spacer(16))

        // --- 明暗 ---------------------------------------------------------
        col.addView(ui.label("明暗模式"))
        col.addView(ui.spacer(8))
        val modeRow = ui.row()
        for ((label, dark) in listOf("亮色" to false, "暗色" to true)) {
            modeRow.addView(
                ui.chip(label, selected = spec.dark == dark) {
                    host.feedback.uiClick()
                    onSpec(spec.copy(dark = dark))
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { marginEnd = ui.dpi(8f) },
            )
        }
        col.addView(modeRow)
        col.addView(ui.spacer(20))

        // --- 预设 ---------------------------------------------------------
        col.addView(ui.label("预设色板"))
        col.addView(ui.spacer(8))
        for (preset in ThemePreset.entries) {
            val preview = Md2Palette.fromSeed(preset.seed, spec.dark)
            val selected = spec.seed == preset.seed && !host.theme.isCustomized
            col.addView(
                ui.selectableRow(
                    titleText = preset.label,
                    subtitle = Md2Palette.toHex(preview.primary),
                    swatchColor = preview.primary,
                    selected = selected,
                ) {
                    host.feedback.uiClick()
                    host.theme.clearOverrides()
                    onSpec(ThemeSpec(seed = preset.seed, dark = spec.dark))
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = ui.dpi(8f) },
            )
        }
        col.addView(ui.spacer(14))

        // --- 自定义主色 ---------------------------------------------------
        col.addView(ui.label("自定义主色"))
        col.addView(ui.spacer(8))

        val hsv = Md2Palette.toHsv(spec.seed)
        var hue = hsv[0]
        var sat = hsv[1]
        var value = hsv[2]

        val previewSwatch = View(host.activity).apply {
            background = ThemeApplier.cardBackground(
                Md2Palette.fromHsv(hue, sat, value), 12f, host.activity,
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ui.dpi(44f),
            )
        }
        col.addView(previewSwatch)
        col.addView(ui.spacer(8))

        val hexLabel = ui.text(Md2Palette.toHex(Md2Palette.fromHsv(hue, sat, value)), Type.LABEL, palette.onSurface)
        col.addView(hexLabel)
        col.addView(ui.spacer(8))

        fun pushSeed() {
            val color = Md2Palette.fromHsv(hue, sat, value)
            previewSwatch.background = ThemeApplier.cardBackground(color, 12f, host.activity)
            hexLabel.text = Md2Palette.toHex(color)
        }

        fun commitSeed() {
            onSpec(spec.copy(seed = Md2Palette.fromHsv(hue, sat, value)))
        }

        col.addView(
            sliderRow(
                host, "色相", hue, 0f, 360f, 360,
                onChange = { hue = it; pushSeed() },
                onCommit = { commitSeed() },
            ),
        )
        col.addView(
            sliderRow(
                host, "饱和", sat * 100f, 0f, 100f, 100,
                onChange = { sat = it / 100f; pushSeed() },
                onCommit = { commitSeed() },
            ),
        )
        col.addView(
            sliderRow(
                host, "明度", value * 100f, 0f, 100f, 100,
                onChange = { value = it / 100f; pushSeed() },
                onCommit = { commitSeed() },
            ),
        )

        col.addView(ui.spacer(12))
        col.addView(hexField(host, "精确输入主色", Md2Palette.toHex(spec.seed)) { color ->
            onSpec(spec.copy(seed = color))
        })
        col.addView(ui.spacer(16))

        // --- 高级槽位 -----------------------------------------------------
        col.addView(ui.label("单独覆盖（可选）"))
        col.addView(ui.spacer(8))
        col.addView(
            hexField(host, "次要色", spec.secondary?.let { Md2Palette.toHex(it) } ?: "") { color ->
                onSpec(spec.copy(secondary = color))
            },
        )
        col.addView(ui.spacer(8))
        col.addView(
            hexField(host, "背景色", spec.background?.let { Md2Palette.toHex(it) } ?: "") { color ->
                onSpec(spec.copy(background = color))
            },
        )
        col.addView(ui.spacer(8))
        col.addView(
            hexField(host, "卡片色", spec.surface?.let { Md2Palette.toHex(it) } ?: "") { color ->
                onSpec(spec.copy(surface = color))
            },
        )
        if (host.theme.isCustomized) {
            col.addView(ui.spacer(8))
            col.addView(
                ui.wideButton("清除覆盖，回到自动派生", filled = false) {
                    host.feedback.uiClick()
                    host.theme.clearOverrides()
                    onSpec(host.theme.spec)
                },
            )
        }
        col.addView(ui.spacer(20))

        // --- 图标 ---------------------------------------------------------
        //
        // 图标是**独立**选择：界面苔绿 + 图标绯红是合法组合，用户要的就是这个。
        // 早先有两版都改错了：一版让图标跟主色自动走（用户还是不能分开设），
        // 一版干脆做成只读（更糟）。现在它是真正可选的一组按钮。
        col.addView(ui.label("桌面图标"))
        col.addView(ui.spacer(4))
        col.addView(
            ui.caption("与界面配色互不影响，可以任意搭配。"),
        )
        col.addView(ui.spacer(10))

        val iconRows = ThemePreset.entries.chunked(3)
        for ((rowIndex, chunk) in iconRows.withIndex()) {
            val iconRow = ui.row()
            for ((i, preset) in chunk.withIndex()) {
                iconRow.addView(
                    iconChip(host, preset, preset == selectedIcon, onIconPreset),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (i < chunk.lastIndex) marginEnd = ui.dpi(8f) },
                )
            }
            // 补齐空位，末行不满时按钮宽度与前面一致。
            for (i in chunk.size until 3) {
                iconRow.addView(
                    View(host.activity),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        .apply { if (i < 2) marginEnd = ui.dpi(8f) },
                )
            }
            col.addView(iconRow)
            if (rowIndex < iconRows.lastIndex) col.addView(ui.spacer(8))
        }

        col.addView(ui.spacer(10))
        // 「跟随主色」是一个显式选项，而不是默认的隐形行为：用户随时能回到自动。
        col.addView(
            ui.chip(
                "跟随界面主色",
                selected = selectedIcon == null,
            ) {
                host.feedback.uiClick()
                onIconPreset(null)
            },
        )
        col.addView(ui.spacer(20))

        // --- 反馈开关 -----------------------------------------------------
        col.addView(ui.label("点击反馈"))
        col.addView(ui.spacer(8))
        val fb = ui.row()
        fb.addView(
            ui.chip("音效 ${if (host.theme.soundEnabled) "开" else "关"}", host.theme.soundEnabled) {
                host.theme.soundEnabled = !host.theme.soundEnabled
                host.feedback.soundEnabled = host.theme.soundEnabled
                host.feedback.uiClick()
                onSpec(spec)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginEnd = ui.dpi(8f) },
        )
        fb.addView(
            ui.chip("震动 ${if (host.theme.hapticsEnabled) "开" else "关"}", host.theme.hapticsEnabled) {
                host.theme.hapticsEnabled = !host.theme.hapticsEnabled
                host.feedback.hapticsEnabled = host.theme.hapticsEnabled
                host.feedback.correct()
                onSpec(spec)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        col.addView(fb)
        col.addView(ui.spacer(20))

        col.addView(
            ui.wideButton("返回", filled = false) {
                host.feedback.uiClick()
                onBack()
            },
        )

        return scroll
    }

    // --- 子控件 -------------------------------------------------------------

    /** 一行"标签 + 滑块 + 数值"。 */
    private fun sliderRow(
        host: AppHost,
        label: String,
        initial: Float,
        min: Float,
        max: Float,
        steps: Int,
        onChange: (Float) -> Unit,
        onCommit: () -> Unit,
    ): LinearLayout {
        val ui = host.ui
        val row = ui.row()
        row.addView(
            ui.text(label, Type.LABEL, host.palette.onSurfaceMuted).apply {
                width = ui.dpi(48f)
            },
        )
        val bar = SeekBar(host.activity).apply {
            this.max = steps
            progress = (((initial - min) / (max - min)) * steps).toInt().coerceIn(0, steps)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) onChange(min + (max - min) * p / steps)
                }

                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = onCommit()
            })
        }
        row.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }

    /** 十六进制输入 + 应用按钮。 */
    private fun hexField(
        host: AppHost,
        label: String,
        initial: String,
        onApply: (Int) -> Unit,
    ): LinearLayout {
        val ui = host.ui
        val palette = host.palette
        val col = ui.column()

        col.addView(ui.text(label, Type.LABEL, palette.onSurfaceMuted))
        col.addView(ui.spacer(6))

        val row = ui.row()
        val input = EditText(host.activity).apply {
            setText(initial)
            hint = "#3F51B5"
            textSize = Type.BODY
            setTextColor(palette.onBackground)
            setHintTextColor(palette.onSurfaceMuted)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = ThemeApplier.outlinedBackground(
                palette.surface, palette.divider, 10f, 1f, host.activity,
            )
            setPadding(ui.dpi(10f), ui.dpi(8f), ui.dpi(10f), ui.dpi(8f))
            isSingleLine = true
        }
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(ui.hSpacer(8))

        val error = ui.text("", Type.CAPTION, palette.error).apply {
            gravity = Gravity.START
        }

        row.addView(ui.button("应用", filled = true) {
            val parsed = Md2Palette.parseHex(input.text.toString())
            if (parsed == null) {
                error.text = "格式不对，应为 #RRGGBB"
            } else {
                error.text = ""
                host.feedback.uiClick()
                onApply(parsed)
            }
        })
        col.addView(row)
        col.addView(error)
        return col
    }

    /**
     * 一个图标选项：色块 + 名字。
     *
     * 色块用该预设自己的 primary 上色，所以"选哪个图标"看颜色就能判断，
     * 不需要真的把桌面图标渲染出来（那要读 PackageManager，还得应付各 ROM）。
     */
    private fun iconChip(
        host: AppHost,
        preset: ThemePreset,
        selected: Boolean,
        onPick: (ThemePreset?) -> Unit,
    ): LinearLayout {
        val ui = host.ui
        val palette = host.palette
        val swatch = Md2Palette.fromSeed(preset.seed, host.theme.spec.dark).primary
        return ui.column().apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            background = if (selected) {
                ThemeApplier.cardBackground(palette.surface, 12f, host.activity)
            } else {
                ThemeApplier.outlinedBackground(
                    palette.surface, palette.divider, 12f, 1f, host.activity,
                )
            }
            val pv = ui.dpi(10f)
            setPadding(ui.dpi(6f), pv, ui.dpi(6f), pv)
            isClickable = true
            isFocusable = true
            contentDescription = "桌面图标 ${preset.label}"
            setOnClickListener {
                host.feedback.uiClick()
                onPick(preset)
            }
            addView(
                View(host.activity).apply {
                    background = ThemeApplier.cardBackground(swatch, 10f, host.activity)
                    layoutParams = LinearLayout.LayoutParams(ui.dpi(30f), ui.dpi(30f))
                },
            )
            addView(ui.spacer(6))
            addView(
                ui.centered(
                    preset.label,
                    Type.CAPTION,
                    if (selected) palette.primary else palette.onSurfaceMuted,
                    bold = selected,
                ),
            )
        }
    }
}
