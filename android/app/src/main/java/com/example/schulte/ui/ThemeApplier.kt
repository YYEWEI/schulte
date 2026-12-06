package com.example.schulte.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * 把 [Md2Palette] 应用到具体 View 上。
 *
 * 只在这一层接触 Android framework：配色计算全在 [Md2Palette] 里，可以在纯
 * JVM 上测；这里只负责把算好的 Int 变成 Drawable / setTextColor。
 */
object ThemeApplier {

    /** 圆角卡片底色。 */
    fun cardBackground(color: Int, radiusDp: Float, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(ctx, radiusDp)
        }

    /** 带描边的卡片。 */
    fun outlinedBackground(
        fill: Int,
        stroke: Int,
        radiusDp: Float,
        strokeDp: Float,
        ctx: Context,
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(ctx, radiusDp)
        setStroke(dp(ctx, strokeDp).toInt(), stroke)
    }

    fun dp(ctx: Context, value: Float): Float = value * ctx.resources.displayMetrics.density

    /**
     * 状态栏/导航栏跟随主题。
     *
     * `statusBarColor` / `navigationBarColor` 在 API 35 起被标记弃用（改由
     * edge-to-edge 与 WindowInsets 控制），但 minSdk 26 到 API 34 的设备仍需要
     * 它们才能让系统栏配色跟上主题。因此这里显式压制弃用警告而不是删掉——
     * 删掉会让老设备的状态栏变成系统默认色，和主题打架。
     */
    @Suppress("DEPRECATION")
    fun applySystemBars(activity: android.app.Activity, palette: Md2Palette) {
        val window = activity.window
        window.statusBarColor = palette.primaryDark
        window.navigationBarColor = palette.surface

        // 亮色主题用深色图标，暗色主题用浅色图标。minSdk 26 起这些 flag 都可用。
        val flags = window.decorView.systemUiVisibility
        window.decorView.systemUiVisibility = if (palette.isDark) {
            flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        } else {
            flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    /** 设置文字颜色与字号（sp 由调用方给）。 */
    fun styleText(view: TextView, color: Int, sizeSp: Float) {
        view.setTextColor(color)
        view.textSize = sizeSp
    }
}
