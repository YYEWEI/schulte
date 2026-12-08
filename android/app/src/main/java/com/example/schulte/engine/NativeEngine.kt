package com.example.schulte.engine

/**
 * Kotlin wrapper over the Rust engine.
 *
 * Design notes:
 *  * This class owns exactly one native handle and frees it in [close], so the
 *    Rust side never leaks even if the UI is recreated (rotation, process death).
 *  * Every native call is `external` and may return a negative error code. Those
 *    are surfaced as [EngineError] rather than silently swallowed, so a bug in
 *    the Rust layer shows up in logs instead of as a frozen UI.
 *  * No game logic lives here. If it did, the Rust core would stop being the
 *    single source of truth and the two would drift.
 */
class NativeEngine private constructor(private var handle: Long) : AutoCloseable {

    /**
     * 兜底释放：`close()` 是正常路径，但异常分支可能漏调。无 Cleaner（minSdk 26
     * 没有 java.lang.ref.Cleaner），所以用 finalize 兜底，确保 native handle
     * 不会因一次漏调而永久泄漏。正常路径 `close()` 后 handle 归零，finalize 是空操作。
     */
    @Suppress("DEPRECATION")
    protected fun finalize() {
        close()
    }

    /** Outcome of a tap, mirroring the Rust `TapOutcome` codes. */
    enum class TapResult(val code: Int) {
        CORRECT(0),
        WRONG(1),
        FINISHED(2),
        IGNORED(3);

        companion object {
            fun fromCode(code: Int): TapResult? = entries.firstOrNull { it.code == code }
        }
    }

    /** Immutable view of engine state, decoded from the packed long array. */
    data class Snapshot(
        val size: Int,
        val phase: Int,
        val progress: Int,
        val total: Int,
        val errors: Int,
        val elapsedMicros: Long,
        val nextCell: Int,
    ) {
        val isReady: Boolean get() = phase == PHASE_READY
        val isRunning: Boolean get() = phase == PHASE_RUNNING
        val isFinished: Boolean get() = phase == PHASE_FINISHED
        val fraction: Float get() = if (total == 0) 0f else progress.toFloat() / total

        companion object {
            const val PHASE_READY = 0
            const val PHASE_RUNNING = 1
            const val PHASE_FINISHED = 2
            const val NO_CELL = -1
        }
    }

    /** A board ready to render. */
    data class Board(
        val size: Int,
        val values: ByteArray,
        val cleared: BooleanArray,
        val hidden: BooleanArray,
    ) {
        fun valueAt(index: Int): Int = values[index].toInt() and 0xFF
    }

    /** True once the handle has been released. */
    val isClosed: Boolean get() = handle == 0L

    /** Start the run timer. Call when the board first becomes visible. */
    fun begin() {
        checkOpen()
        val rc = nativeBegin(handle)
        if (rc != OK) throw EngineError("begin failed: $rc")
    }

    /** Tap a cell by index. */
    fun tap(cell: Int): TapResult {
        checkOpen()
        val code = nativeTap(handle, cell)
        if (code < 0) throw EngineError("tap failed: $code")
        return TapResult.fromCode(code)
            ?: throw EngineError("unknown tap outcome: $code")
    }

    /** Current state. */
    fun snapshot(): Snapshot {
        checkOpen()
        val raw = nativeSnapshot(handle)
            ?: throw EngineError("snapshot returned null")
        if (raw.size != 7) throw EngineError("snapshot had ${raw.size} fields, expected 7")
        return Snapshot(
            size = raw[0].toInt(),
            phase = raw[1].toInt(),
            progress = raw[2].toInt(),
            total = raw[3].toInt(),
            errors = raw[4].toInt(),
            elapsedMicros = raw[5],
            nextCell = raw[6].toInt(),
        )
    }

    /** Board contents plus per-cell cleared/hidden flags. */
    fun board(): Board {
        checkOpen()
        val values = nativeBoard(handle) ?: throw EngineError("board returned null")
        val clearedBytes = nativeCleared(handle) ?: throw EngineError("cleared returned null")
        // Take the size from the snapshot rather than sqrt(values.size): the
        // engine knows the exact grid dimension, and float rounding has no
        // business deciding it.
        val size = snapshot().size
        if (values.size != size * size) {
            throw EngineError("board had ${values.size} cells, expected ${size * size}")
        }

        val cleared = BooleanArray(clearedBytes.size) { clearedBytes[it].toInt() != 0 }
        // Hidden-ness is derived per cell; asking Rust keeps the rule logic in
        // one place instead of duplicating "hidden mode" semantics in Kotlin.
        val hidden = BooleanArray(values.size) { i -> nativeIsHidden(handle, i) }
        return Board(size, values, cleared, hidden)
    }

    /**
     * Append the finished run to [json].
     *
     * Returns null when the native layer failed; otherwise the updated document
     * plus whether this run set a new personal best for its rule/size pair. The
     * verdict comes from Rust — the UI never computes it, so there is only one
     * definition of "best".
     */
    fun record(json: String, nowMs: Long): RecordOutcome? {
        checkOpen()
        val raw = nativeRecord(handle, json, nowMs) ?: return null
        if (raw.size != 2) return null
        val updated = raw[0] as? String ?: return null
        val isBest = raw[1] as? Boolean ?: false
        return RecordOutcome(updated, isBest)
    }

    /** Result of persisting a run. */
    data class RecordOutcome(val json: String, val isNewBest: Boolean)

    /**
     * Cumulative elapsed micros at each correct tap, in tap order.
     *
     * Drives the result screen's per-step chart: the difference between
     * consecutive entries is how long that single cell took to find.
     */
    fun steps(): LongArray {
        checkOpen()
        return nativeSteps(handle) ?: LongArray(0)
    }

    /** Cell index of each correct tap, in tap order. Used by replay. */
    fun tapOrder(): IntArray {
        checkOpen()
        return nativeTapOrder(handle) ?: IntArray(0)
    }

    override fun close() {
        if (handle != 0L) {
            nativeFree(handle)
            handle = 0L
        }
    }

    private fun checkOpen() {
        if (handle == 0L) throw EngineError("engine already closed")
    }

    /** Thrown when the native layer reports an error. */
    class EngineError(message: String) : RuntimeException(message)

    companion object {
        const val OK = 0

        /**
         * Create an engine instance.
         *
         * @param size grid side length (3..10); the Rust side clamps.
         * @param ruleId one of [RuleIds]; unknown ids fall back to ascending.
         * @param seed when non-null the board is reproducible (used by tests).
         * @param shuffle one of [ShuffleIds]; unknown ids fall back to normal.
         */
        fun create(
            size: Int,
            ruleId: String,
            seed: Long? = null,
            shuffle: String = ShuffleIds.NORMAL,
        ): NativeEngine {
            loadLibrary()
            val h = nativeNewWithShuffle(size, ruleId, shuffle, seed ?: 0L, seed != null)
            if (h == 0L) throw EngineError("failed to create engine")
            return NativeEngine(h)
        }

        /** Normalise/repair a stored document. Never throws for non-null input. */
        fun normalize(json: String): String {
            loadLibrary()
            return nativeNormalize(json)
        }

        /** Best time for a rule/size pair in micros, or -1 when none. */
        fun bestMicros(json: String, ruleId: String, size: Int): Long {
            loadLibrary()
            return nativeBestMicros(json, ruleId, size)
        }

        /**
         * 全部成绩的 CSV 文本。
         *
         * 格式由 Rust 决定（`Store::to_csv`），Kotlin 不复制列定义。
         */
        fun exportCsv(json: String): String {
            loadLibrary()
            return nativeExportCsv(json) ?: ""
        }

        /**
         * 把 CSV 导入现有存档。
         *
         * Rust 负责解析、去重、合并与重算最佳，Kotlin 只负责搬运字符串。
         * 返回值带一行 `#imported=…` 元信息，这里已经拆掉，调用方拿到的
         * [ImportOutcome.json] 永远是干净的存档 JSON。
         */
        fun importCsv(json: String, csv: String): ImportOutcome {
            loadLibrary()
            val raw = nativeImportCsv(json, csv) ?: return ImportOutcome(json)
            val nl = raw.indexOf('\n')
            if (nl < 0) return ImportOutcome(raw)
            val body = raw.substring(0, nl)
            val meta = raw.substring(nl + 1)
            fun field(name: String): Int = meta
                .split(';')
                .firstOrNull { it.startsWith("$name=") }
                ?.substringAfter('=')
                ?.toIntOrNull() ?: 0
            return ImportOutcome(
                json = body,
                imported = field("imported"),
                duplicates = field("duplicates"),
                skipped = field("skipped"),
                rows = field("rows"),
                dropped = field("dropped"),
            )
        }

        /** Number of saved runs, or -1 if the document is unreadable. */
        fun historyLength(json: String): Int {
            loadLibrary()
            return nativeHistoryLen(json)
        }

        /** Average micros per cell for a finished run, or -1. */
        fun averageMicros(size: Int, elapsedMicros: Long): Long {
            loadLibrary()
            return nativeAverageMicros(size, elapsedMicros)
        }

        /**
         * Today's statistics as a JSON document.
         *
         * The day window is computed by the host because "today" depends on the
         * user's timezone; aggregation itself stays in Rust so the UI never
         * re-implements the store schema.
         */
        fun stats(
            json: String,
            ruleId: String,
            shuffleId: String,
            size: Int,
            dayStartMs: Long,
            dayEndMs: Long,
        ): String {
            loadLibrary()
            return nativeStats(json, ruleId, shuffleId, size, dayStartMs, dayEndMs) ?: "{}"
        }

        /** Engine version, shown in settings/about. */
        fun version(): String {
            loadLibrary()
            return nativeVersion()
        }

        @Volatile
        private var loaded = false

        /**
         * Load `libschulte_ffi.so`.
         *
         * Synchronised because Compose can touch this from several threads on
         * first launch; `System.loadLibrary` is not reentrant-safe by itself.
         */
        @Synchronized
        private fun loadLibrary() {
            if (loaded) return
            System.loadLibrary("schulte_ffi")
            loaded = true
        }

        // -- native ----------------------------------------------------------

        @JvmStatic private external fun nativeNew(size: Int, ruleId: String, seed: Long, useSeed: Boolean): Long

        @JvmStatic private external fun nativeNewWithShuffle(
            size: Int,
            ruleId: String,
            shuffleId: String,
            seed: Long,
            useSeed: Boolean,
        ): Long
        @JvmStatic private external fun nativeFree(handle: Long)
        @JvmStatic private external fun nativeBegin(handle: Long): Int
        @JvmStatic private external fun nativeTap(handle: Long, cell: Int): Int
        @JvmStatic private external fun nativeSnapshot(handle: Long): LongArray?
        @JvmStatic private external fun nativeBoard(handle: Long): ByteArray?
        @JvmStatic private external fun nativeCleared(handle: Long): ByteArray?
        // Returns `jboolean` (JNI signature `Z`), which Kotlin maps to Boolean.
        // Declaring this as Byte would be a signature mismatch even though both
        // are one byte wide.
        @JvmStatic private external fun nativeIsHidden(handle: Long, cell: Int): Boolean
        // Returns Object[2] = [String, Boolean]; see the Rust `nativeRecord`.
        @JvmStatic private external fun nativeRecord(handle: Long, json: String, nowMs: Long): Array<Any>?
        @JvmStatic private external fun nativeSteps(handle: Long): LongArray?
        @JvmStatic private external fun nativeTapOrder(handle: Long): IntArray?
        @JvmStatic private external fun nativeStats(
            json: String,
            ruleId: String,
            shuffleId: String,
            size: Int,
            dayStartMs: Long,
            dayEndMs: Long,
        ): String?
        @JvmStatic private external fun nativeBestMicros(json: String, ruleId: String, size: Int): Long
        @JvmStatic private external fun nativeNormalize(json: String): String

        @JvmStatic private external fun nativeImportCsv(json: String, csv: String): String?
        @JvmStatic private external fun nativeHistoryLen(json: String): Int
        @JvmStatic private external fun nativeExportCsv(json: String): String?
        @JvmStatic private external fun nativeVersion(): String
        @JvmStatic private external fun nativeAverageMicros(size: Int, elapsedMicros: Long): Long
    }
}

/** Rule ids, mirrored from Rust's `RULE_IDS`. Keep the two lists in sync. */
object RuleIds {
    const val ASCENDING = "asc"
    const val DESCENDING = "desc"
    const val ALTERNATING = "alt"
    const val HIDDEN = "hidden"
    const val BLIND = "blind"
    /** 每点对一个数字就重新打乱棋盘，正序找。 */
    const val RANDOM = "random"

    /** 同上，倒序找。 */
    const val RANDOM_DESCENDING = "random_desc"

    val ALL = listOf(
        ASCENDING, DESCENDING, ALTERNATING, HIDDEN, BLIND, RANDOM, RANDOM_DESCENDING,
    )

    /** 会把棋盘打乱的规则：界面据此提示"数字会跑"。 */
    fun reshuffles(ruleId: String): Boolean = ruleId == RANDOM || ruleId == RANDOM_DESCENDING

    /** 数字全程不显示的规则，界面要据此清空格子文字。 */
    fun hidesAllValues(ruleId: String): Boolean = ruleId == BLIND
}

/** 导入结果：合并后的存档 + 各计数，供界面如实汇报。 */
data class ImportOutcome(
    val json: String,
    val imported: Int = 0,
    val duplicates: Int = 0,
    val skipped: Int = 0,
    val rows: Int = 0,
    val dropped: Int = 0,
) {
    /**
     * 给用户看的一句话。
     *
     * [dropped] 必须报出来：存档只留最新 50 局，导入一大批时会被静默截断，
     * 只说"导入 200"就是骗人。
     */
    fun describe(): String {
        if (rows == 0) return "文件里没有可读的记录"
        val parts = mutableListOf("导入 $imported")
        if (duplicates > 0) parts += "重复 $duplicates"
        if (skipped > 0) parts += "跳过 $skipped"
        if (dropped > 0) parts += "超出上限舍弃 $dropped"
        return parts.joinToString(" · ")
    }
}

/** 打乱强度。id 与 Rust 侧 `Shuffle::id()` 一一对应。 */
object ShuffleIds {
    const val NORMAL = "normal"
    const val EASY = "easy"

    val ALL = listOf(NORMAL, EASY)
}

/** 支持的网格尺寸，从 3×3 到 10×10。 */
object GridSizes {
    val ALL = (3..10).toList()
}
