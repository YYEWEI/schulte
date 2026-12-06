package com.example.schulte.app

import android.app.Activity
import android.content.ComponentName
import android.content.pm.PackageManager
import com.example.schulte.ui.ThemePreset

/**
 * 桌面图标的换色。
 *
 * Android 不允许在运行时替换已安装应用的图标资源，标准做法是预先声明多个
 * `activity-alias`，每个挂一个不同颜色的图标，然后通过
 * [PackageManager.setComponentEnabledSetting] 只启用其中一个。
 *
 * 因此"换图标颜色"实际是"换用哪个预置图标"：自定义主色会映射到色相最接近的
 * 预设。这是平台限制，不是实现偷懒。
 */
object IconSwitcher {

    /** 每个预设对应的 alias 全名。必须与 AndroidManifest.xml 一致。 */
    private val ALIASES: Map<ThemePreset, String> = mapOf(
        ThemePreset.LIGHT_BLUE to "com.example.schulte.LauncherLightBlue",
        ThemePreset.INDIGO to "com.example.schulte.LauncherIndigo",
        ThemePreset.TEAL to "com.example.schulte.LauncherTeal",
        ThemePreset.DEEP_ORANGE to "com.example.schulte.LauncherOrange",
        ThemePreset.PURPLE to "com.example.schulte.LauncherPurple",
        ThemePreset.BLUE_GREY to "com.example.schulte.LauncherBlueGrey",
        ThemePreset.GREEN to "com.example.schulte.LauncherGreen",
        ThemePreset.CRIMSON to "com.example.schulte.LauncherCrimson",
        ThemePreset.AMBER to "com.example.schulte.LauncherAmber",
    )

    /**
     * 直接指定用哪个预设图标。
     *
     * 这是**独立**于界面主色的选择：界面可以苔绿、图标可以绯红，两者互不影响。
     * 用户明确要的就是这个——早先把图标钉死成"跟随主色"是理解错了需求。
     */
    fun applyPreset(activity: Activity, preset: ThemePreset): Boolean {
        val pm = activity.packageManager
        val targetAlias = ALIASES[preset] ?: return false

        val pkg = activity.packageName
        return try {
            // 先启用目标，再禁用其余。顺序很重要：全禁用会短暂出现"没有图标"，
            // 某些启动器会把那个空档缓存下来。
            setEnabled(pm, pkg, targetAlias, true)
            for ((other, alias) in ALIASES) {
                if (other != preset) setEnabled(pm, pkg, alias, false)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 让桌面图标跟随 [color]。
     *
     * 只在"用户没有单独指定过图标"时才用它（首次启动、或用户点了"跟随主色"）。
     * 一旦用户显式选了某个图标，就该走 [applyPreset]，不能再被主色覆盖。
     */
    fun apply(activity: Activity, color: Int): Boolean =
        applyPreset(activity, ThemePreset.nearest(color))

    /** 预设对应的显示名，界面上用。 */
    fun label(preset: ThemePreset): String = preset.label

    private fun setEnabled(pm: PackageManager, pkg: String, alias: String, enabled: Boolean) {
        val component = ComponentName(pkg, alias)
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
    }

    /** 当前生效的 alias（用于界面上显示勾选）。 */
    fun current(activity: Activity): ThemePreset? {
        val pm = activity.packageManager
        val pkg = activity.packageName
        for ((preset, alias) in ALIASES) {
            val component = ComponentName(pkg, alias)
            val state = pm.getComponentEnabledSetting(component)
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return preset
        }
        return null
    }
}
