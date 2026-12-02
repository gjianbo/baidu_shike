package com.hnwd.bdplayer

/** 首次同步建立基线，之后按文件 ID 和修改时间检测新增或更新。 */
internal fun directoryUpdates(fresh: List<PanEntry>, previous: Map<String, Long>?): List<PanEntry> {
    if (previous == null) return emptyList()
    return fresh.filter { entry ->
        val modifiedAt = previous[entry.fileId]
        modifiedAt == null || entry.modifiedAt > modifiedAt
    }
}

/** 保留缓存中的完整列表，补上本次检测到但未写进缓存的条目。 */
internal fun mergeRecentUpdates(
    cached: List<PanEntry>,
    detected: List<Pair<PanEntry, Long>>,
): List<Pair<PanEntry, Long>> {
    val detectionTimes = detected.associate { (entry, time) -> entryKey(entry) to time }
    val known = cached.map { entry ->
        val modifiedAt = entry.modifiedAt
        val time = if (modifiedAt in 1 until 10_000_000_000L) modifiedAt * 1_000 else modifiedAt
        entry to (detectionTimes[entryKey(entry)] ?: time)
    }
    return (known + detected).distinctBy { entryKey(it.first) }.sortedByDescending { it.second }
}

/**
 * 「最近更新」页的行模型与文案。
 *
 * 页面把一个 ListView 分成两类行：日期小节头 + 条目。分组和文案都做成纯函数；
 * 时间到「天」的换算由调用方注入 [dayKeyOf] / [dayLabelOf]（真实实现用本地时区日历），
 * 这样 JVM 单测不需要 Android 的日期工具。
 */

internal sealed class RecentUpdateRow {
    /** 日期小节，[label] 已格式化好（如「11月30日」），不含条数。 */
    data class DayHeader(val label: String, val count: Int) : RecentUpdateRow()

    data class EntryRow(val entry: PanEntry, val detectedAt: Long) : RecentUpdateRow()
}

/** 按 [dayKeyOf] 把已按时间倒序的条目切成日期小节，组内顺序保持输入顺序。 */
internal fun groupRecentUpdates(
    entries: List<Pair<PanEntry, Long>>,
    dayKeyOf: (Long) -> Long,
): List<Pair<Long, List<Pair<PanEntry, Long>>>> {
    val groups = LinkedHashMap<Long, MutableList<Pair<PanEntry, Long>>>()
    entries.forEach { item ->
        groups.getOrPut(dayKeyOf(item.second)) { mutableListOf() }.add(item)
    }
    return groups.map { it.key to it.value.toList() }
}

/** 摊平成 adapter 需要的行序列：每天先出小节头，再出当天的条目。 */
internal fun recentUpdateRows(
    entries: List<Pair<PanEntry, Long>>,
    dayKeyOf: (Long) -> Long,
    dayLabelOf: (Long) -> String,
): List<RecentUpdateRow> {
    val rows = mutableListOf<RecentUpdateRow>()
    groupRecentUpdates(entries, dayKeyOf).forEach { (day, items) ->
        rows.add(RecentUpdateRow.DayHeader(dayLabelOf(day), items.size))
        items.forEach { rows.add(RecentUpdateRow.EntryRow(it.first, it.second)) }
    }
    return rows
}

/** 日期小节的显示文案：「11月30日 · 7 条」；日期取不到时只显示条数。 */
internal fun recentDayTitle(dayLabel: String, count: Int): String =
    if (dayLabel.isEmpty()) "$count 条" else "$dayLabel · $count 条"

/** 条目副信息：「视频 · 14:20」，缺失的部分自动省掉，不留孤立分隔符。 */
internal fun recentEntryMeta(kindLabel: String, timeText: String): String =
    listOf(kindLabel, timeText).filter { it.isNotEmpty() }.joinToString(" · ")

/**
 * 条目所在的文件夹（相对所属来源根）。
 *
 * 网盘目录来源的 `path` 是「/父目录/文件名」，群组来源只有文件名，
 * 两者都要能给出人话：有层级写路径，没有就写「根目录」。
 */
internal fun recentEntryFolder(path: String, name: String): String {
    val trimmed = path.trim().trimEnd('/')
    val parent = when {
        trimmed.isEmpty() -> ""
        trimmed == name -> ""
        else -> trimmed.substringBeforeLast('/', "").let { if (it == trimmed) "" else it }
    }
    return parent.ifEmpty { "根目录" }
}


/** 弹层副标题：「冰窟熊三平台永更8 · 群组 · 12 条」，条数为 0 时写「暂无更新」。 */
internal fun recentUpdateSubtitle(sourceName: String, kindLabel: String, count: Int): String {
    val parts = mutableListOf<String>()
    if (sourceName.isNotEmpty()) parts.add(sourceName)
    if (kindLabel.isNotEmpty()) parts.add(kindLabel)
    parts.add(if (count == 0) "暂无更新" else "$count 条")
    return parts.joinToString(" · ")
}

/** 副标题用的来源短标签：平台前缀已在别处交代，这里只说类型。 */
internal fun sourceKindShortLabel(source: ShareSource): String = when {
    source.provider == SourceProvider.QUARK -> "夸克"
    sourceKindOf(source.id) == SourceKind.CONTACT -> "联系人"
    sourceKindOf(source.id) == SourceKind.DIRECTORY -> "网盘目录"
    else -> "群组"
}

/** 时间戳折到当天 0 点（本地时区），作为日期分组的键。 */
internal fun dayStartOf(millis: Long): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = millis
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

/** 日期小节标签：今天 / 昨天 / 11月30日。 */
internal fun recentDayLabel(dayStart: Long, todayStart: Long, yesterdayStart: Long): String = when (dayStart) {
    todayStart -> "今天"
    yesterdayStart -> "昨天"
    else -> java.text.SimpleDateFormat("M月d日", java.util.Locale.getDefault())
        .format(java.util.Date(dayStart))
}

/** 条目副信息里的时刻，精确到分钟。 */
internal fun recentClock(millis: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))
