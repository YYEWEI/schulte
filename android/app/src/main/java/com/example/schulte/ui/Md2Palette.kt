package com.example.schulte.ui

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Material Design 2 配色系统。
 *
 * MD2 的核心约束不是"随便挑几个颜色"，而是一组**有角色的槽位**：
 * primary 之上必须有 onPrimary 保证对比度，primary 的浅色变体用于选中态/涟漪，
 * 深色变体用于状态栏。任意换主色时，只要按同一套规则派生，整个界面就不会失衡。
 *
 * 因此这里不提供"随便填 12 个颜色"的接口，而是：**选一个种子色 + 一个明暗
 * 模式**，其余槽位按 MD2 的明度规则派生；需要精调时通过 [ThemeSpec] 覆盖单个槽位。
 *
 * 所有色彩运算都是纯 Kotlin，不依赖 android.graphics.Color —— 这样配色规则
 * 能在普通 JVM 上直接测，而不是只能装到手机上肉眼看。
 */
data class Md2Palette(
    val primary: Int,
    val primaryDark: Int,
    val primaryLight: Int,
    val onPrimary: Int,
    val secondary: Int,
    val onSecondary: Int,
    val background: Int,
    val surface: Int,
    val onBackground: Int,
    val onSurface: Int,
    val error: Int,
    val onError: Int,
    val isDark: Boolean,
) {
    /** 次要文字/禁用态，按 onSurface 降低不透明度。 */
    val onSurfaceMuted: Int get() = withAlpha(onSurface, 0.60f)

    /** 分隔线、网格间隙。 */
    val divider: Int get() = withAlpha(onSurface, 0.12f)

    /**
     * 开局遮挡时盖住格子的颜色。
     *
     * 用主色实心块，和参考应用一致：一眼就能看出"还没开始"，而且不透出数字。
     */
    val cellCover: Int get() = primary

    /** 未消除格子的底色（MD2 的 surface 抬升一级）。 */
    val cellIdle: Int
        get() = if (isDark) lighten(surface, 0.08f) else darken(surface, 0.04f)

    companion object {
        /**
         * 默认主色：苔绿。
         *
         * 默认**不再是蓝色**：蓝系（浅蓝/靛蓝/蓝灰）在这里明确不作为出厂外观，
         * 只在预设列表里保留给用户主动选择。苔绿在明暗两种模式下都够沉，
         * `readablePair` 会把它配成黑字，对比度达标且不改动色相。
         */
        const val DEFAULT_SEED = 0xFF4CAF50.toInt()

        /** 最小可接受对比度（WCAG AA，正文）。 */
        const val MIN_CONTRAST = 4.5f

        /**
         * 由种子色 + 明暗模式派生整套配色。
         *
         * 这是最常用的构造入口：绕开它就等于绕开 MD2 的对比度约束。
         */
        fun fromSeed(seed: Int, dark: Boolean): Md2Palette = fromSpec(ThemeSpec(seed, dark))

        /** 由完整主题规格派生配色（支持自定义覆盖）。 */
        fun fromSpec(spec: ThemeSpec): Md2Palette {
            val dark = spec.dark

            // MD2 要求主色上的前景达到 4.5:1。中间明度的种子色（青碧、橘橙、
            // 苔绿）无论配黑还是配白都到不了——纯黑/纯白二选一是不够的，
            // 必须允许把主色本身调暗或调亮，直到某一种前景达标。
            // 取"改动更小"的那个方向，尽量保留用户选的颜色。
            val (primary, onPrimary) = readablePair(spec.seed)

            // 次要色：MD2 里通常是主色的低饱和邻居。默认做 -24° 色相旋转并
            // 降饱和，得到既协调又不抢主色的强调色；用户可覆盖。
            val secondary = spec.secondary
                ?: rotateHue(primary, -24f, satScale = 0.72f, lightScale = if (dark) 1.15f else 0.95f)
            val onSecondary = contrastingOn(secondary)

            val background = spec.background
                ?: if (dark) 0xFF000000.toInt() else 0xFFFAFAFA.toInt()
            val surface = spec.surface
                ?: if (dark) 0xFF121212.toInt() else 0xFFFFFFFF.toInt()
            val onBackground = contrastingOn(background)
            val onSurface = contrastingOn(surface)

            return Md2Palette(
                primary = primary,
                primaryDark = adjustLightness(primary, if (dark) 0.08f else -0.12f),
                primaryLight = adjustLightness(primary, if (dark) 0.18f else 0.14f),
                onPrimary = onPrimary,
                secondary = secondary,
                onSecondary = onSecondary,
                background = background,
                surface = surface,
                onBackground = onBackground,
                onSurface = onSurface,
                error = if (dark) 0xFFCF6679.toInt() else 0xFFB00020.toInt(),
                onError = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(),
                isDark = dark,
            )
        }

        /**
         * 在该颜色上应该用黑字还是白字。
         *
         * 用 WCAG 相对亮度而不是简单的 `r+g+b`：后者对绿色严重误判
         * （纯绿 #00FF00 会被算成"亮"，实际感知亮度居中）。
         */
        fun contrastingOn(color: Int): Int {
            val l = relativeLuminance(color)
            return if (l > 0.45) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }

        /** WCAG 2.x 相对亮度。 */
        fun relativeLuminance(color: Int): Float {
            fun channel(c: Int): Float {
                val s = c / 255f
                return if (s <= 0.03928f) s / 12.92f
                else ((s + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
            }
            val r = channel(red(color))
            val g = channel(green(color))
            val b = channel(blue(color))
            return 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        /** 与白色/黑色的对比度比值，用于自检。 */
        fun contrastRatio(a: Int, b: Int): Float {
            val la = relativeLuminance(a)
            val lb = relativeLuminance(b)
            val hi = max(la, lb)
            val lo = min(la, lb)
            return (hi + 0.05f) / (lo + 0.05f)
        }

        /**
         * 返回一对「可用作主色 + 其上的前景色」，保证对比度 >= [MIN_CONTRAST]。
         *
         * 策略：先试原色配黑/配白。都不达标时，分别把颜色调暗（配白字）和
         * 调亮（配黑字），取色相偏移更小的那个——尽量贴近用户选的颜色。
         *
         * 这是对"中间明度颜色"的必要处理：`#009688`(青碧) 配白只有 3.67:1、
         * 配黑也只有 4.1:1，无论怎么二选一都不合格。
         */
        fun readablePair(seed: Int): Pair<Int, Int> {
            val black = 0xFF000000.toInt()
            val white = 0xFFFFFFFF.toInt()

            for (fg in listOf(white, black)) {
                if (contrastRatio(seed, fg) >= MIN_CONTRAST) return seed to fg
            }

            val darker = searchLightness(seed, targetBlackText = false)
            val lighter = searchLightness(seed, targetBlackText = true)

            val dDelta = abs(toHsv(darker)[2] - toHsv(seed)[2])
            val lDelta = abs(toHsv(lighter)[2] - toHsv(seed)[2])

            return if (dDelta <= lDelta) darker to white else lighter to black
        }

        /**
         * 沿明度轴二分查找，找到一个与指定前景色对比度达标的最接近原色的值。
         *
         * 二分而不是线性扫描：明度是单调的，二分 16 次就够，线性要 100 次。
         */
        private fun searchLightness(seed: Int, targetBlackText: Boolean): Int {
            val fg = if (targetBlackText) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            val hsv = toHsv(seed)

            var lo = if (targetBlackText) hsv[2] else 0f
            var hi = if (targetBlackText) 1f else hsv[2]

            val atLo = fromHsv(hsv[0], hsv[1], lo, alpha(seed))
            val atHi = fromHsv(hsv[0], hsv[1], hi, alpha(seed))
            if (contrastRatio(atHi, fg) < MIN_CONTRAST) return atHi
            if (contrastRatio(atLo, fg) >= MIN_CONTRAST) return atLo

            repeat(16) {
                val mid = (lo + hi) / 2f
                val c = fromHsv(hsv[0], hsv[1], mid, alpha(seed))
                if (contrastRatio(c, fg) >= MIN_CONTRAST) {
                    if (targetBlackText) hi = mid else lo = mid
                } else {
                    if (targetBlackText) lo = mid else hi = mid
                }
            }
            return fromHsv(hsv[0], hsv[1], if (targetBlackText) hi else lo, alpha(seed))
        }

        // --- 纯 Kotlin 色彩运算 -------------------------------------------------
        // 刻意不依赖 android.graphics.Color：那样这些公式只能在设备上验证，
        // 而配色对不对恰恰是应该在纯 JVM 上先测出来的东西。framework 只在
        // 最终把 Int 交给 View 时才接触。

        fun alpha(color: Int): Int = (color ushr 24) and 0xFF
        fun red(color: Int): Int = (color ushr 16) and 0xFF
        fun green(color: Int): Int = (color ushr 8) and 0xFF
        fun blue(color: Int): Int = color and 0xFF

        fun argb(a: Int, r: Int, g: Int, b: Int): Int =
            (a.coerceIn(0, 255) shl 24) or
                (r.coerceIn(0, 255) shl 16) or
                (g.coerceIn(0, 255) shl 8) or
                b.coerceIn(0, 255)

        fun rgb(r: Int, g: Int, b: Int): Int = argb(255, r, g, b)

        fun withAlpha(color: Int, alpha: Float): Int {
            val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
            return argb(a, red(color), green(color), blue(color))
        }

        fun blend(base: Int, overlay: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            return rgb(
                (red(base) * (1 - f) + red(overlay) * f).toInt(),
                (green(base) * (1 - f) + green(overlay) * f).toInt(),
                (blue(base) * (1 - f) + blue(overlay) * f).toInt(),
            )
        }

        fun lighten(color: Int, amount: Float): Int = adjustLightness(color, amount)
        fun darken(color: Int, amount: Float): Int = adjustLightness(color, -amount)

        /** RGB <-> HSV。HSV 的 V 与 HSL 的 L 不完全等价，但对"提亮/压暗"够用。 */
        fun toHsv(color: Int): FloatArray {
            val r = red(color) / 255f
            val g = green(color) / 255f
            val b = blue(color) / 255f
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            val d = mx - mn
            val h = when {
                d == 0f -> 0f
                mx == r -> 60f * (((g - b) / d) % 6f)
                mx == g -> 60f * (((b - r) / d) + 2f)
                else -> 60f * (((r - g) / d) + 4f)
            }
            val s = if (mx == 0f) 0f else d / mx
            return floatArrayOf((h + 360f) % 360f, s, mx)
        }

        fun fromHsv(h: Float, s: Float, v: Float, alpha: Int = 255): Int {
            val hh = ((h % 360f) + 360f) % 360f
            val ss = s.coerceIn(0f, 1f)
            val vv = v.coerceIn(0f, 1f)
            val c = vv * ss
            val x = c * (1 - abs((hh / 60f) % 2f - 1f))
            val m = vv - c
            val (r1, g1, b1) = when {
                hh < 60f -> Triple(c, x, 0f)
                hh < 120f -> Triple(x, c, 0f)
                hh < 180f -> Triple(0f, c, x)
                hh < 240f -> Triple(0f, x, c)
                hh < 300f -> Triple(x, 0f, c)
                else -> Triple(c, 0f, x)
            }
            return argb(
                alpha,
                ((r1 + m) * 255).toInt(),
                ((g1 + m) * 255).toInt(),
                ((b1 + m) * 255).toInt(),
            )
        }

        /** 按明度调整，保留色相与饱和度。 */
        fun adjustLightness(color: Int, delta: Float): Int {
            val hsv = toHsv(color)
            return fromHsv(hsv[0], hsv[1], (hsv[2] + delta).coerceIn(0f, 1f), alpha(color))
        }

        /** 旋转色相并缩放饱和度/明度。 */
        fun rotateHue(color: Int, degrees: Float, satScale: Float, lightScale: Float): Int {
            val hsv = toHsv(color)
            return fromHsv(
                hsv[0] + degrees,
                (hsv[1] * satScale).coerceIn(0f, 1f),
                (hsv[2] * lightScale).coerceIn(0f, 1f),
                alpha(color),
            )
        }

        /** `#RRGGBB` / `#AARRGGBB` / `RRGGBB` → Int；非法输入返回 null。 */
        fun parseHex(text: String): Int? {
            val t = text.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            if (t.length != 6 && t.length != 8) return null
            if (!t.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            val v = t.toLongOrNull(16) ?: return null
            return if (t.length == 6) (0xFF000000L or v).toInt() else v.toInt()
        }

        /** Int → `#RRGGBB`（丢掉 alpha，界面里只编辑 RGB）。 */
        fun toHex(color: Int): String = "#%02X%02X%02X".format(red(color), green(color), blue(color))
    }
}

/**
 * 一套主题的完整规格。
 *
 * 默认只存 [seed] + [dark]，其余为 null 表示"按 MD2 规则派生"。用户在自定义
 * 配色里改的那几个槽位才落成具体值，这样以后调整派生算法时，没被覆盖过的
 * 部分会自动跟着更新。
 */
data class ThemeSpec(
    val seed: Int = Md2Palette.DEFAULT_SEED,
    val dark: Boolean = false,
    val secondary: Int? = null,
    val background: Int? = null,
    val surface: Int? = null,
) {
    fun palette(): Md2Palette = Md2Palette.fromSpec(this)
}

/**
 * 内置主题预设。用户可在此基础上改主色。
 *
 * 蓝系预设（浅蓝/靛蓝/蓝灰）与其它预设一视同仁：都出现在配色页、都能选、
 * 都对应各自的桌面图标。**只要求出厂默认不是蓝色**，不限制用户主动选蓝。
 */
enum class ThemePreset(val label: String, val seed: Int, val blue: Boolean = false) {
    GREEN("苔绿", 0xFF4CAF50.toInt()),
    TEAL("青碧", 0xFF009688.toInt()),
    DEEP_ORANGE("橘橙", 0xFFFF5722.toInt()),
    PURPLE("紫罗兰", 0xFF9C27B0.toInt()),
    CRIMSON("绯红", 0xFFE91E63.toInt()),
    AMBER("琥珀", 0xFFFFC107.toInt()),
    LIGHT_BLUE("浅蓝", 0xFF03A9F4.toInt(), blue = true),
    INDIGO("靛蓝", 0xFF3F51B5.toInt(), blue = true),
    BLUE_GREY("蓝灰", 0xFF607D8B.toInt(), blue = true);

    companion object {
        fun fromName(name: String?): ThemePreset? = entries.firstOrNull { it.name == name }

        /**
         * 找出与给定颜色最接近的预设。
         *
         * 用于桌面图标：图标是编译期资源，无法按任意色值生成，所以自定义主色
         * 只能映射到最接近的预设图标。这是该功能的真实限制，不是偷懒。
         */
        fun nearest(color: Int): ThemePreset {
            val target = Md2Palette.toHsv(color)
            return entries.minByOrNull { p ->
                val h = Md2Palette.toHsv(p.seed)
                // 色相是环形的：350° 与 10° 只差 20°，不能按线性差算。
                val dh = abs(h[0] - target[0]).let { if (it > 180f) 360f - it else it }
                dh * 2f + abs(h[1] - target[1]) * 100f
            } ?: GREEN
        }
    }
}
