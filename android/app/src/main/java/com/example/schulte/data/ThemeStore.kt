package com.example.schulte.data

import com.example.schulte.engine.ShuffleIds
import android.content.Context
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.ThemePreset
import com.example.schulte.ui.ThemeSpec

/**
 * 主题与反馈开关的本地存储。
 *
 * 用 SharedPreferences 而不是引擎的 JSON 文档：这些是纯 UI 偏好，引擎既不知道
 * 也不关心；混进成绩文档里会让 Rust 的 schema 为一个纯展示问题不断升级。
 *
 * 只有被用户显式改过的槽位才落盘（[ThemeSpec] 里为 null 表示"按规则派生"），
 * 这样以后调整派生算法时，没被覆盖过的部分会自动跟着更新。
 */
class ThemeStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 当前主题规格。
     *
     * 关键点：**没被用户显式选过时，一律用 [Md2Palette.DEFAULT_SEED]**，而不是
     * 读回存的旧值。
     *
     * 早先直接 `getInt(KEY_SEED, DEFAULT_SEED)`，导致改过默认色之后老用户仍然
     * 看到旧颜色——因为他们的 prefs 里还留着上一次选的种子色，"换默认"对他们
     * 完全无效。加一个"是否显式选过"的标记把这两种情况区分开。
     */
    var spec: ThemeSpec
        get() {
            val chosen = prefs.getBoolean(KEY_SEED_CHOSEN, false)
            return ThemeSpec(
                seed = if (chosen) prefs.getInt(KEY_SEED, Md2Palette.DEFAULT_SEED)
                else Md2Palette.DEFAULT_SEED,
                dark = prefs.getBoolean(KEY_DARK, false),
                secondary = if (chosen) readColor(KEY_SECONDARY) else null,
                background = if (chosen) readColor(KEY_BACKGROUND) else null,
                surface = if (chosen) readColor(KEY_SURFACE) else null,
            )
        }
        set(value) {
            prefs.edit().apply {
                putBoolean(KEY_SEED_CHOSEN, true)
                putInt(KEY_SEED, value.seed)
                putBoolean(KEY_DARK, value.dark)
                writeColor(KEY_SECONDARY, value.secondary)
                writeColor(KEY_BACKGROUND, value.background)
                writeColor(KEY_SURFACE, value.surface)
            }.apply()
        }

    var soundEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND, true)
        set(value) = prefs.edit().putBoolean(KEY_SOUND, value).apply()

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS, value).apply()

    /**
     * 开局倒计时是否开启。
     *
     * 关掉之后棋盘直接亮出来、立刻起表——这是给"只想马上开始"的人用的。
     * 关掉不影响"点一下开局"：那是遮挡期间的行为，没有遮挡就没有这一层。
     */
    var countdownEnabled: Boolean
        get() = prefs.getBoolean(KEY_COUNTDOWN, true)
        set(value) = prefs.edit().putBoolean(KEY_COUNTDOWN, value).apply()

    /**
     * 对局中点击格子的动画是否开启。
     *
     * 默认开。关掉之后点格子没有任何视觉反馈，只靠声音和震动——有人觉得
     * 动画干扰视觉搜索，也有人单纯想省电，所以给个开关。
     */
    var tapAnimationEnabled: Boolean
        get() = prefs.getBoolean(KEY_TAP_ANIM, true)
        set(value) = prefs.edit().putBoolean(KEY_TAP_ANIM, value).apply()

    /**
     * 桌面图标用哪个预设，独立于界面主色。
     *
     * `null` = 用户没单独选过，此时图标跟随主色；一旦用户显式选过某个图标，
     * 之后改主色都不再动图标——这正是"图标要独立"的含义。
     */
    var iconPreset: ThemePreset?
        get() = ThemePreset.fromName(prefs.getString(KEY_ICON_PRESET, null))
        set(value) = prefs.edit()
            .putString(KEY_ICON_PRESET, value?.name)
            .apply()

    /**
     * 打乱强度。
     *
     * 存 id 而不是枚举：Rust 的 `Shuffle::id()` 是唯一真源，多存一层枚举映射
     * 只会多一个不一致的机会。读到不认识的 id 就退回普通打乱。
     */
    var shuffle: String
        get() = prefs.getString(KEY_SHUFFLE, ShuffleIds.NORMAL) ?: ShuffleIds.NORMAL
        set(value) = prefs.edit().putString(KEY_SHUFFLE, value).apply()

    /** 用户是否改过任何一个槽位（决定"自定义"在界面上是否高亮）。 */
    val isCustomized: Boolean
        get() = spec.secondary != null || spec.background != null || spec.surface != null

    /** 恢复成纯派生配色，清掉所有覆盖。 */
    fun clearOverrides() {
        prefs.edit()
            .remove(KEY_SECONDARY)
            .remove(KEY_BACKGROUND)
            .remove(KEY_SURFACE)
            .apply()
    }

    /**
     * 恢复出厂外观：连"选过"的标记一起清掉，下次读取会回到默认苔绿。
     */
    fun resetToDefault() {
        prefs.edit()
            .remove(KEY_SEED)
            .remove(KEY_SEED_CHOSEN)
            .remove(KEY_ICON_PRESET)
            .remove(KEY_DARK)
            .remove(KEY_SECONDARY)
            .remove(KEY_BACKGROUND)
            .remove(KEY_SURFACE)
            .apply()
    }

    // SharedPreferences 没有 nullable Int，用"存在性"表达 null。
    private fun readColor(key: String): Int? =
        if (prefs.contains(key)) prefs.getInt(key, 0) else null

    private fun writeColor(key: String, value: Int?) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putInt(key, value)
        editor.apply()
    }

    private companion object {
        const val PREFS = "schulte_prefs"
        const val KEY_SEED = "theme_seed"
        const val KEY_SEED_CHOSEN = "theme_seed_chosen"
        const val KEY_DARK = "theme_dark"
        const val KEY_SECONDARY = "theme_secondary"
        const val KEY_BACKGROUND = "theme_background"
        const val KEY_SURFACE = "theme_surface"
        const val KEY_SOUND = "sound_enabled"
        const val KEY_HAPTICS = "haptics_enabled"
        const val KEY_COUNTDOWN = "countdown_enabled"
        const val KEY_TAP_ANIM = "tap_animation_enabled"
        const val KEY_SHUFFLE = "shuffle_mode"
        const val KEY_ICON_PRESET = "icon_preset"
    }
}
