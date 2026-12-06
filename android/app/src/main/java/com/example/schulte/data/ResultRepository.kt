package com.example.schulte.data

import android.content.Context
import com.example.schulte.engine.NativeEngine
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/**
 * 成绩文档的读写与统计查询。
 *
 * 刻意"薄"：只负责把 JSON 字符串交给引擎、把引擎返回的字符串落盘。解析、
 * 迁移、校验、聚合全部在 Rust —— Kotlin 侧不复制 schema，格式变更是单语言改动。
 *
 * 写盘用"临时文件 + rename"：Android 随时可能杀进程，写了一半的历史文件会
 * 丢掉全部过往成绩。
 */
class ResultRepository(context: Context) {

    private val file = File(context.filesDir, FILE_NAME)

    /** 原始文档，没有存档时返回空文档。 */
    fun load(): String {
        if (!file.exists()) return NativeEngine.normalize("")
        return try {
            NativeEngine.normalize(file.readText())
        } catch (e: Exception) {
            // 读不出来就从空白开始，不能因为一个坏文件打不开应用。
            NativeEngine.normalize("")
        }
    }

    /** 原子覆盖写。 */
    fun save(json: String) {
        val tmp = File(file.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(json)
        // rename() 在同一文件系统上是原子的：崩溃后要么旧文件、要么新文件，
        // 不会留下截断的混合体。
        if (!tmp.renameTo(file)) {
            file.writeText(json)
            tmp.delete()
        }
    }

    /**
     * 落盘一局成绩。
     *
     * [nowMs] 是宿主墙钟（epoch 毫秒）。核心只有单调时钟，不知道"今天是哪天"，
     * 所以时间戳必须由这里给。
     *
     * 失败时返回原文档 + `isNewBest = false`，让存储故障退化成"这局没记上"，
     * 而不是崩溃或错误地报新纪录。
     */
    fun recordRun(engine: NativeEngine, nowMs: Long = System.currentTimeMillis()): NativeEngine.RecordOutcome {
        val current = load()
        val outcome = engine.record(current, nowMs)
            ?: return NativeEngine.RecordOutcome(current, false)
        save(outcome.json)
        return outcome
    }

    /**
     * 从 CSV 文本导入成绩。
     *
     * 解析、去重、合并、重算最佳全部在 Rust：导入格式与导出格式是同一套
     * schema，两边各写一份解析器迟早会不一致。这里只负责把结果落盘。
     *
     * 无论导入是否成功都返回 [ImportOutcome]，界面据此如实汇报"导入几局、
     * 重复几局、跳过几行"，而不是笼统地说成功。
     */
    fun importCsv(csv: String): com.example.schulte.engine.ImportOutcome {
        val outcome = NativeEngine.importCsv(load(), csv)
        // 一行都没导进来就别覆盖存档：避免把"文件选错了"变成"数据被重写"。
        if (outcome.imported > 0) save(outcome.json)
        return outcome
    }

    /** 某个 (规则, 尺寸) 的历史最佳，微秒；无记录返回 null。 */
    fun bestMicros(ruleId: String, size: Int): Long? {
        val v = NativeEngine.bestMicros(load(), ruleId, size)
        return if (v < 0) null else v
    }

    /** 已保存的总局数。 */
    fun historyCount(json: String = load()): Int =
        NativeEngine.historyLength(json).coerceAtLeast(0)

    /** 全部成绩的 CSV 文本（列定义在 Rust 侧）。 */
    fun exportCsv(): String = NativeEngine.exportCsv(load())

    /** 一条历史成绩。 */
    data class RunRow(
        val ruleId: String,
        val size: Int,
        val errors: Int,
        val elapsedMicros: Long,
        val recordedAtMs: Long,
        /** 打乱强度；旧记录没有这一列时为空串。 */
        val shuffleId: String = "",
    )

    /**
     * 历史成绩，**最新在前**。
     *
     * 数据来源是引擎导出的 CSV，而不是自己解析存档 JSON：列定义与行序都归 Rust
     * 管，这里只做字段拆分。CSV 里是时间正序，展示时反过来更符合直觉。
     */
    fun history(): List<RunRow> {
        val csv = exportCsv()
        if (csv.isBlank()) return emptyList()
        return csv.lineSequence()
            .drop(1) // 表头
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val f = line.split(',')
                if (f.size < 6) return@mapNotNull null
                val size = f[1].toIntOrNull() ?: return@mapNotNull null
                val errors = f[2].toIntOrNull() ?: return@mapNotNull null
                val micros = f[3].toLongOrNull() ?: return@mapNotNull null
                val at = f[5].toLongOrNull() ?: 0L
                RunRow(f[0], size, errors, micros, at, f.getOrNull(6)?.trim().orEmpty())
            }
            .toList()
            .asReversed()
    }

    /**
     * 今日统计。
     *
     * [shuffleId] 决定打乱强度。普通和简单的成绩不可比，混在一起算平均没有
     * 意义，所以统计按强度分开。传空串表示不限强度。
     */
    fun todayStats(
        ruleId: String,
        size: Int,
        shuffleId: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): DayStats {
        val (start, end) = dayWindow(nowMs)
        val json = NativeEngine.stats(load(), ruleId, shuffleId, size, start, end)
        return DayStats.parse(json)
    }

    /** 清空成绩，保留偏好。 */
    fun clear() {
        save(NativeEngine.normalize(""))
    }

    /** 今日统计的解析结果。 */
    data class DayStats(
        val todayCount: Int,
        val todayBest: Long?,
        val todayAvg: Long?,
        val allBest: Long?,
        val totalRuns: Int,
    ) {
        companion object {
            val EMPTY = DayStats(0, null, null, null, 0)

            fun parse(json: String): DayStats = try {
                val o = JSONObject(json)
                DayStats(
                    todayCount = o.optInt("todayCount", 0),
                    todayBest = o.optLongOrNull("todayBest"),
                    todayAvg = o.optLongOrNull("todayAvg"),
                    allBest = o.optLongOrNull("allBest"),
                    totalRuns = o.optInt("totalRuns", 0),
                )
            } catch (_: Exception) {
                EMPTY
            }

            private fun JSONObject.optLongOrNull(key: String): Long? =
                if (isNull(key) || !has(key)) null else optLong(key)
        }
    }

    companion object {
        private const val FILE_NAME = "schulte_results.json"

        /**
         * 本地时区的"今天"窗口 `[start, end)`。
         *
         * 用 Calendar 而不是手算 86400000：夏令时切换那天不是 24 小时。
         */
        fun dayWindow(nowMs: Long): Pair<Long, Long> {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val start = cal.timeInMillis
            cal.add(Calendar.DAY_OF_YEAR, 1)
            return start to cal.timeInMillis
        }
    }
}
