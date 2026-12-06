package com.example.schulte.ui

/**
 * 全应用唯一的字号表。
 *
 * 之前每个页面各自写 `textSize = 26f` / `28f` / `30f`，同一层级的文字在不同
 * 页面大小不一，观感很散。这里把字号收敛成 6 个有语义的档位，任何界面都只
 * 从这 6 个里取，不再出现魔法数字。
 *
 * 档位之间的比例是 1.25 左右（接近传统字号阶梯），保证相邻层级可辨识但不突兀。
 */
object Type {
    /** 结果页主标题（"完成"）、首页大标题。 */
    const val DISPLAY = 30f

    /** 区块标题（"外观与配色"）。 */
    const val TITLE = 22f

    /** 卡片里的主要数字（用时、局数）。 */
    const val HEADLINE = 18f

    /** 正文、按钮文字、列表项。 */
    const val BODY = 15f

    /** 次要标签（"网格尺寸"、"模式"）。 */
    const val LABEL = 13f

    /** 说明、脚注。 */
    const val CAPTION = 12f

    /**
     * 计时器专用字号，配等宽字体。
     *
     * 比 DISPLAY 略小是因为它和"错误 0"、退出按钮在同一行；等宽保证数字
     * 跳动时不会左右抖。
     */
    const val TIMER = 28f
}
