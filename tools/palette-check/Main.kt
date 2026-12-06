// 配色规则的可执行校验。
//
// 这些规则（对比度、色相环、明暗派生）如果只靠肉眼看截图，回归了也不会有人
// 发现。放在这里用 kotlinc 直接跑，不依赖 Android 运行时——Md2Palette 本身
// 就是纯 Kotlin，这正是当初把它写成不依赖 android.graphics.Color 的原因。
import com.example.schulte.ui.Md2Palette
import com.example.schulte.ui.ThemePreset

private var failures = 0

private fun check(name: String, condition: Boolean, detail: String = "") {
    if (condition) {
        println("  ok   $name")
    } else {
        failures++
        println("  FAIL $name $detail")
    }
}

fun main() {
    println("== 预设色板对比度（WCAG AA 4.5:1）==")
    for (preset in ThemePreset.entries) {
        for (dark in listOf(false, true)) {
            val p = Md2Palette.fromSeed(preset.seed, dark)
            val onPrimary = Md2Palette.contrastRatio(p.primary, p.onPrimary)
            val onSurface = Md2Palette.contrastRatio(p.surface, p.onSurface)
            val onBg = Md2Palette.contrastRatio(p.background, p.onBackground)
            val tag = "${preset.label}${if (dark) "-暗" else "-亮"}"
            check("$tag onPrimary", onPrimary >= 4.5f, "got %.2f".format(onPrimary))
            check("$tag onSurface", onSurface >= 4.5f, "got %.2f".format(onSurface))
            check("$tag onBackground", onBg >= 4.5f, "got %.2f".format(onBg))
        }
    }

    println("== 边界颜色 ==")
    check("纯白种子配黑字", Md2Palette.fromSeed(0xFFFFFFFF.toInt(), false).onPrimary == 0xFF000000.toInt())
    check("纯黑种子配白字", Md2Palette.fromSeed(0xFF000000.toInt(), true).onPrimary == 0xFFFFFFFF.toInt())

    println("== HSV 往返 ==")
    for (h in 0..360 step 15) {
        val c = Md2Palette.fromHsv(h.toFloat(), 1f, 1f)
        val back = Md2Palette.toHsv(c)
        val dh = kotlin.math.abs(back[0] - h.toFloat()).let { if (it > 180f) 360f - it else it }
        check("hue $h 往返", dh <= 1.5f, "got %.1f".format(back[0]))
        check("hue $h 保 alpha", Md2Palette.alpha(c) == 255)
    }

    println("== 明暗派生 ==")
    val light = Md2Palette.fromSeed(0xFF3F51B5.toInt(), false)
    val dark = Md2Palette.fromSeed(0xFF3F51B5.toInt(), true)
    check("暗色 surface 更暗",
        Md2Palette.relativeLuminance(dark.surface) < Md2Palette.relativeLuminance(light.surface))
    check("暗色背景更暗",
        Md2Palette.relativeLuminance(dark.background) < Md2Palette.relativeLuminance(light.background))
    // 棋盘刻意不区分"已消除"外观（见 GridView 注释），所以这里只校验
    // 格子底色与文字色的对比度够不够看清数字。
    val cellContrast = Md2Palette.contrastRatio(light.cellIdle, light.onSurface)
    check("格子底色与数字对比 >= 4.5", cellContrast >= 4.5f, "got %.2f".format(cellContrast))
    val cellContrastDark = Md2Palette.contrastRatio(dark.cellIdle, dark.onSurface)
    check("暗色格子对比 >= 4.5", cellContrastDark >= 4.5f, "got %.2f".format(cellContrastDark))

    println("== 十六进制解析 ==")
    check("#RRGGBB", Md2Palette.parseHex("#3F51B5") == 0xFF3F51B5.toInt())
    check("无井号", Md2Palette.parseHex("3F51B5") == 0xFF3F51B5.toInt())
    check("0x 前缀", Md2Palette.parseHex("0x3F51B5") == 0xFF3F51B5.toInt())
    check("AARRGGBB", Md2Palette.parseHex("#803F51B5") == 0x803F51B5.toInt())
    check("非法长度被拒", Md2Palette.parseHex("#12345") == null)
    check("非法字符被拒", Md2Palette.parseHex("#GGGGGG") == null)
    check("空串被拒", Md2Palette.parseHex("") == null)

    println("== 预设最近色 ==")
    for (preset in ThemePreset.entries) {
        check("${preset.label} 映射到自己", ThemePreset.nearest(preset.seed) == preset)
    }
    check("默认色是苔绿", Md2Palette.DEFAULT_SEED == ThemePreset.GREEN.seed)
    check("默认色不是蓝系", ThemePreset.nearest(Md2Palette.DEFAULT_SEED).blue == false)
    check("蓝系仍可选中", ThemePreset.entries.count { it.blue } == 3)
    // 色相环边界：350° 的粉红应更接近绯红而不是蓝灰。
    check("环向距离", ThemePreset.nearest(0xFFFF1744.toInt()) == ThemePreset.CRIMSON)

    println()
    if (failures == 0) {
        println("全部通过")
    } else {
        println("$failures 项失败")
        kotlin.system.exitProcess(1)
    }
}
