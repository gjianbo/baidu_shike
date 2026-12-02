package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentUpdateLogicTest {
    private val video = PanEntry("group", "message", "owner", "file-1", "第一课.mp4", "", "", false)
    private val audio = video.copy(fileId = "file-2", name = "第二课.mp3")

    /** 一天 = 86_400_000ms；用它把时间戳折成「第几天」。 */
    private val dayKey: (Long) -> Long = { it / 86_400_000L }
    private val dayLabel: (Long) -> String = { "第${it}天" }

    @Test
    fun combinesDetectedUpdatesWithCachedEntriesWithoutDroppingOlderRows() {
        val cachedVideo = video.copy(modifiedAt = 1_700_000_000_000L)
        val cachedAudio = audio.copy(modifiedAt = 1_700_000_001L)
        val uncached = video.copy(fileId = "file-3")
        val detectedAt = 1_700_000_100_000L

        val result = mergeRecentUpdates(
            listOf(cachedVideo, cachedAudio),
            listOf(video to detectedAt, uncached to detectedAt),
        )

        assertEquals(listOf(cachedVideo to detectedAt, uncached to detectedAt, cachedAudio to 1_700_000_001_000L), result)
    }

    @Test
    fun detectsUpdatedFilesBeyondPreviewLimitAndDoesNotFlagLegacyUnknownTimestamps() {
        val baseline = (1..205).associate { "file-$it" to 100L }
        val updated = video.copy(fileId = "file-205", modifiedAt = 200)
        val unchanged = video.copy(fileId = "file-204", modifiedAt = 100)
        val added = video.copy(fileId = "new-file", modifiedAt = 1)
        val fresh = listOf(updated, unchanged, added)

        assertEquals(listOf(updated, added), directoryUpdates(fresh, baseline))
        assertEquals(listOf(added), directoryUpdates(fresh, baseline + ("file-205" to Long.MAX_VALUE)))
        assertTrue(directoryUpdates(fresh, null).isEmpty())
    }

    @Test
    fun entriesOfSameDayShareOneGroup() {
        val groups = groupRecentUpdates(listOf(video to 86_400_000L, audio to 86_400_000L + 500), dayKey)
        assertEquals(1, groups.size)
        assertEquals(2, groups.first().second.size)
        assertEquals("file-1", groups.first().second[0].first.fileId)
        assertEquals("file-2", groups.first().second[1].first.fileId)
    }

    @Test
    fun groupsFollowInputOrderSoNewestDayComesFirst() {
        val groups = groupRecentUpdates(
            listOf(video to 3 * 86_400_000L, audio to 1 * 86_400_000L),
            dayKey,
        )
        assertEquals(listOf(3L, 1L), groups.map { it.first })
    }

    @Test
    fun emptyInputProducesNoRows() {
        assertTrue(recentUpdateRows(emptyList(), dayKey, dayLabel).isEmpty())
    }

    @Test
    fun rowsPutOneHeaderBeforeEachDayEntries() {
        val rows = recentUpdateRows(
            listOf(video to 3 * 86_400_000L, audio to 3 * 86_400_000L + 10, video.copy(fileId = "f3") to 86_400_000L),
            dayKey,
            dayLabel,
        )
        assertEquals(5, rows.size)
        val header = rows[0] as RecentUpdateRow.DayHeader
        assertEquals("第3天", header.label)
        assertEquals(2, header.count)
        assertTrue(rows[1] is RecentUpdateRow.EntryRow)
        assertTrue(rows[2] is RecentUpdateRow.EntryRow)
        val second = rows[3] as RecentUpdateRow.DayHeader
        assertEquals(1, second.count)
        assertTrue(rows[4] is RecentUpdateRow.EntryRow)
    }

    @Test
    fun dayTitleCarriesCount() {
        assertEquals("11月30日 · 7 条", recentDayTitle("11月30日", 7))
        assertEquals("1 条", recentDayTitle("", 1))
    }

    @Test
    fun entryMetaSkipsMissingPart() {
        assertEquals("视频 · 14:20", recentEntryMeta("视频", "14:20"))
        assertEquals("视频", recentEntryMeta("视频", ""))
        assertEquals("14:20", recentEntryMeta("", "14:20"))
    }

    @Test
    fun entryFolderShowsParentPath() {
        assertEquals("/电影/2026", recentEntryFolder("/电影/2026/复仇者.mp4", "复仇者.mp4"))
        assertEquals("/电影", recentEntryFolder("/电影/复仇者.mp4", "复仇者.mp4"))
    }

    @Test
    fun entryFolderFallsBackToRoot() {
        // 群组条目只有文件名；根目录下的文件也没有上级可写。
        assertEquals("根目录", recentEntryFolder("复仇者.mp4", "复仇者.mp4"))
        assertEquals("根目录", recentEntryFolder("/复仇者.mp4", "复仇者.mp4"))
        assertEquals("根目录", recentEntryFolder("", "复仇者.mp4"))
    }

    @Test
    fun entryFolderIgnoresTrailingSlash() {
        assertEquals("/电影/2026", recentEntryFolder("/电影/2026/复仇者.mp4/", "复仇者.mp4"))
    }

    @Test
    fun subtitleJoinsNameKindAndCount() {
        assertEquals("学习群 · 群组 · 12 条", recentUpdateSubtitle("学习群", "群组", 12))
        assertEquals("学习群 · 群组 · 暂无更新", recentUpdateSubtitle("学习群", "群组", 0))
        assertEquals("群组 · 3 条", recentUpdateSubtitle("", "群组", 3))
    }
}
