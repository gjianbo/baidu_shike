package com.hnwd.bdplayer

/**
 * 播放历史「按时间清理」的纯判定逻辑，不依赖 Android 框架，便于 JVM 单测覆盖。
 *
 * 口径是阈值式：删除 `updatedAt <= cutoff` 的记录，保留最近的。
 * 「一周前 / 一个月前 / 三个月前」按固定天数算阈值，不用自然周/月边界，
 * 避免「上周」与「上个月」范围重叠。早期版本写入的记录没有 updatedAt，
 * 读出来是 0，会小于任何正常阈值，因此自动归入「更早」被清理。
 */
internal enum class HistoryCleanupRange(val label: String, val days: Int?) {
    WEEK("一周前", 7),
    MONTH("一个月前", 30),
    THREE_MONTHS("三个月前", 90),
    ALL("全部", null),
}

internal object HistoryCleanupLogic {
    const val DAY_MILLIS = 24L * 60 * 60 * 1000

    /** [HistoryCleanupRange.ALL] 返回 [Long.MAX_VALUE]，使所有记录都命中。 */
    fun cutoff(nowMillis: Long, range: HistoryCleanupRange): Long {
        val days = range.days ?: return Long.MAX_VALUE
        return nowMillis - days * DAY_MILLIS
    }

    fun shouldRemove(updatedAt: Long, cutoff: Long): Boolean = updatedAt <= cutoff

    /** UI 二次确认前先算命中条数，保证提示与实际删除口径一致。 */
    fun <T> matchingCount(items: List<T>, updatedAt: (T) -> Long, cutoff: Long): Int =
        items.count { shouldRemove(updatedAt(it), cutoff) }

    fun confirmMessage(range: HistoryCleanupRange, count: Int): String = when (range) {
        HistoryCleanupRange.ALL ->
            "将删除全部 $count 条播放记录及此账号保存的所有续播点。网盘文件不受影响。"
        else ->
            "将删除${range.label}及更早的 $count 条播放记录及对应续播点，最近的记录会保留。网盘文件不受影响。"
    }

    fun resultMessage(count: Int): String =
        if (count > 0) "已清除 $count 条播放记录" else "没有符合条件的记录"
}
