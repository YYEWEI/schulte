package com.example.schulte.ui

import android.content.Context
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 界面构件工厂。
 *
 * 每个页面都通过这个类拿控件，而不是各自 `TextView(this).apply { ... }`。
 * 这样字号、圆角、内边距、颜色只有一处定义——"不同页面字号不一致"这类问题
 * 从结构上就不会再出现。
 *
 * 一个实例绑定一套 [palette]；换主题时重建实例并重绘页面。
 */
class Ui(val ctx: Context, val palette: Md2Palette) {

    fun dp(v: Float): Float = v * ctx.resources.displayMetrics.density
    fun dpi(v: Float): Int = dp(v).toInt()

    // --- 文字 ---------------------------------------------------------------

    /** 基础文字：字号只能取 [Type] 里的档位。 */
    fun text(
        s: CharSequence,
        sizeSp: Float,
        color: Int = palette.onBackground,
        bold: Boolean = false,
    ): TextView = TextView(ctx).apply {
        text = s
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
    }

    /** 居中文字（标题、按钮内文字用）。 */
    fun centered(
        s: CharSequence,
        sizeSp: Float,
        color: Int = palette.onBackground,
        bold: Boolean = false,
    ): TextView = text(s, sizeSp, color, bold).apply { gravity = Gravity.CENTER }

    /** 区块标题。 */
    fun title(s: CharSequence): TextView =
        text(s, Type.TITLE, palette.onBackground, bold = true)

    /** 次要标签，如"网格尺寸"。 */
    fun label(s: CharSequence): TextView =
        text(s, Type.LABEL, palette.onSurfaceMuted)

    /** 说明文字。 */
    fun caption(s: CharSequence): TextView =
        text(s, Type.CAPTION, palette.onSurfaceMuted)

    /** 卡片里的主要数字。 */
    fun headline(s: CharSequence, color: Int = palette.onBackground): TextView =
        text(s, Type.HEADLINE, color, bold = true)

    // --- 容器 ---------------------------------------------------------------

    fun column(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
    }

    fun row(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun card(radiusDp: Float = 14f): LinearLayout = column().apply {
        background = ThemeApplier.cardBackground(palette.surface, radiusDp, ctx)
        val p = dpi(16f)
        setPadding(p, p, p, p)
    }

    /** 竖向留白。用固定高度而不是 margin，插入/删除时不影响相邻控件。 */
    fun spacer(heightDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(1, dpi(heightDp.toFloat()))
    }

    fun hSpacer(widthDp: Int): View = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dpi(widthDp.toFloat()), 1)
    }

    /** 一个可点击的色块。 */
    fun swatch(color: Int, sizeDp: Int, radiusDp: Float = 8f): View = View(ctx).apply {
        background = ThemeApplier.cardBackground(color, radiusDp, ctx)
        layoutParams = LinearLayout.LayoutParams(dpi(sizeDp.toFloat()), dpi(sizeDp.toFloat()))
    }

    // --- 按钮 ---------------------------------------------------------------

    /**
     * MD2 按钮：filled 是实心主色按钮，否则是描边按钮。
     *
     * 用 Button 而不是自绘 View，是为了白拿系统的涟漪反馈与无障碍支持。
     */
    fun button(label: String, filled: Boolean = true, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = Type.BODY
            setTextColor(if (filled) palette.onPrimary else palette.primary)
            background = if (filled) {
                ThemeApplier.cardBackground(palette.primary, 24f, ctx)
            } else {
                ThemeApplier.outlinedBackground(palette.surface, palette.primary, 24f, 1.5f, ctx)
            }
            val padH = dpi(20f)
            val padV = dpi(12f)
            setPadding(padH, padV, padH, padV)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { onClick() }
        }

    /** 撑满宽度的按钮。 */
    fun wideButton(label: String, filled: Boolean = true, onClick: () -> Unit): Button =
        button(label, filled, onClick).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

    /**
     * 选择芯片（尺寸/模式/明暗）。
     *
     * 选中态用实心主色，未选中用描边，和 [button] 共用同一套视觉语言。
     */
    fun chip(label: String, selected: Boolean, onClick: () -> Unit): Button =
        Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = Type.BODY
            setTextColor(if (selected) palette.onPrimary else palette.onSurface)
            background = if (selected) {
                ThemeApplier.cardBackground(palette.primary, 20f, ctx)
            } else {
                ThemeApplier.outlinedBackground(palette.surface, palette.divider, 20f, 1f, ctx)
            }
            val padH = dpi(14f)
            val padV = dpi(10f)
            setPadding(padH, padV, padH, padV)
            minHeight = 0
            minimumHeight = 0
            setOnClickListener { onClick() }
        }

    /**
     * 纯图标按钮（顶栏用）。
     *
     * 图标本身是矢量 drawable，颜色在这里按主题 tint —— 一套图标吃所有配色，
     * 不需要为每种主题各做一份。
     */
    fun iconButton(
        iconRes: Int,
        tint: Int,
        sizeDp: Int = 34,
        contentDescription: String? = null,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(ctx).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.FIT_CENTER
        colorFilter = PorterDuffColorFilter(tint, PorterDuff.Mode.SRC_IN)
        background = ThemeApplier.cardBackground(
            Md2Palette.withAlpha(palette.onSurface, 0.06f),
            sizeDp / 2f,
            ctx,
        )
        val pad = dpi(sizeDp * 0.24f)
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(dpi(sizeDp.toFloat()), dpi(sizeDp.toFloat()))
        this.contentDescription = contentDescription
        setOnClickListener { onClick() }
    }

    // --- 组合 ---------------------------------------------------------------

    /** "标签 —— 值" 一行。 */
    fun statRow(labelText: String, valueText: String): LinearLayout = row().apply {
        addView(
            text(labelText, Type.BODY, palette.onSurfaceMuted),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(headline(valueText))
    }

    /** 可点击的整行（带色块、主文字、右侧勾选）。 */
    fun selectableRow(
        titleText: String,
        subtitle: String?,
        swatchColor: Int?,
        selected: Boolean,
        onClick: () -> Unit,
    ): LinearLayout = row().apply {
        isClickable = true
        isFocusable = true
        background = if (selected) {
            ThemeApplier.cardBackground(palette.primary, 24f, ctx)
        } else {
            ThemeApplier.outlinedBackground(palette.surface, palette.divider, 24f, 1f, ctx)
        }
        val padH = dpi(16f)
        val padV = dpi(12f)
        setPadding(padH, padV, padH, padV)
        setOnClickListener { onClick() }

        if (swatchColor != null) {
            addView(swatch(swatchColor, 22, 11f).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd = dpi(12f)
            })
        }

        val texts = column()
        texts.addView(
            text(
                titleText,
                Type.BODY,
                if (selected) palette.onPrimary else palette.onBackground,
                bold = selected,
            ),
        )
        if (subtitle != null) {
            texts.addView(
                text(
                    subtitle,
                    Type.CAPTION,
                    if (selected) Md2Palette.withAlpha(palette.onPrimary, 0.75f) else palette.onSurfaceMuted,
                ),
            )
        }
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (selected) {
            addView(text("✓", Type.BODY, palette.onPrimary, bold = true))
        }
    }
}
