package com.example.schulte.app

import com.example.schulte.data.ResultRepository

/**
 * 一局结束后，结果页需要的全部数据。
 *
 * 单独建模型而不是把引擎句柄传进结果页：结果页是纯展示，不该能再去 tap 引擎；
 * 而且句柄在离开对局时就释放了，留着它迟早出悬空引用。
 */
data class RunResult(
    val size: Int,
    val ruleId: String,
    val elapsedMicros: Long,
    val errors: Int,
    /** 每步的累计微秒，用于曲线图。 */
    val steps: LongArray,
    /** 每步点中的格子索引，用于回放。 */
    val tapOrder: IntArray,
    /** 棋盘最终数字，回放时按原样画出来。 */
    val boardValues: ByteArray,
    /** 该模式的隐藏规则（回放时已消除格子是否隐藏）。 */
    val hiddenFlags: BooleanArray,
    val isNewBest: Boolean,
    /** 本局之前的历史最佳，用于"最佳 → 本局"的对比。 */
    val previousBest: Long?,
    val today: ResultRepository.DayStats,
) {
    /** 平均每格微秒。 */
    val averageMicros: Long
        get() {
            val cells = size * size
            return if (cells <= 0) 0 else elapsedMicros / cells
        }

    /** 与历史最佳的差值（负数表示更快）。 */
    val deltaVsBest: Long?
        get() = previousBest?.let { elapsedMicros - it }
}
