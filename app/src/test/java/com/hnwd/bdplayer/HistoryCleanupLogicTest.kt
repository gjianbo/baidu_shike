package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryCleanupLogicTest {
    private val now = 1_800_000_000_000L

    @Test
    fun cutoff_usesFixedDayThresholds() {
        assertEquals(now - 7 * HistoryCleanupLogic.DAY_MILLIS,
            HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.WEEK))
        assertEquals(now - 30 * HistoryCleanupLogic.DAY_MILLIS,
            HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.MONTH))
        assertEquals(now - 90 * HistoryCleanupLogic.DAY_MILLIS,
            HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.THREE_MONTHS))
    }

    @Test
    fun cutoff_allSelectsEveryRecord() {
        assertEquals(Long.MAX_VALUE, HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.ALL))
        assertTrue(HistoryCleanupLogic.shouldRemove(now, Long.MAX_VALUE))
        assertTrue(HistoryCleanupLogic.shouldRemove(now + 1, Long.MAX_VALUE))
    }

    @Test
    fun shouldRemove_boundaryIsInclusiveAndNewerRecordsStay() {
        val cutoff = HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.WEEK)
        assertTrue(HistoryCleanupLogic.shouldRemove(cutoff - 1, cutoff))
        assertTrue(HistoryCleanupLogic.shouldRemove(cutoff, cutoff))
        assertFalse(HistoryCleanupLogic.shouldRemove(cutoff + 1, cutoff))
        assertTrue(HistoryCleanupLogic.shouldRemove(now - 8 * HistoryCleanupLogic.DAY_MILLIS, cutoff))
    }

    @Test
    fun shouldRemove_missingTimestampFallsIntoOlderBucket() {
        val cutoff = HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.WEEK)
        assertTrue(HistoryCleanupLogic.shouldRemove(0L, cutoff))
        assertTrue(HistoryCleanupLogic.shouldRemove(1L, cutoff))
    }

    @Test
    fun shouldRemove_futureTimestampIsKept() {
        val cutoff = HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.MONTH)
        assertFalse(HistoryCleanupLogic.shouldRemove(now + HistoryCleanupLogic.DAY_MILLIS, cutoff))
    }

    @Test
    fun matchingCount_countsOnlyMatchingItems() {
        val cutoff = HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.WEEK)
        val items = listOf(
            0L,                                     // 老数据，无时间戳
            now - 8 * HistoryCleanupLogic.DAY_MILLIS, // 一周前
            cutoff,                                  // 恰好边界
            cutoff + 1,                              // 边界之后，保留
            now,                                     // 刚刚播放
        )
        assertEquals(3, HistoryCleanupLogic.matchingCount(items, { it }, cutoff))
        assertEquals(5, HistoryCleanupLogic.matchingCount(items, { it }, Long.MAX_VALUE))
        assertEquals(0, HistoryCleanupLogic.matchingCount(emptyList<Long>(), { it }, cutoff))
    }

    @Test
    fun confirmMessage_mentionsScopeAndCount() {
        val week = HistoryCleanupLogic.confirmMessage(HistoryCleanupRange.WEEK, 12)
        assertTrue(week.contains("一周前"))
        assertTrue(week.contains("12 条"))
        assertTrue(week.contains("最近的记录会保留"))
        val all = HistoryCleanupLogic.confirmMessage(HistoryCleanupRange.ALL, 40)
        assertTrue(all.contains("全部"))
        assertTrue(all.contains("40 条"))
        assertFalse(all.contains("最近的记录会保留"))
    }

    @Test
    fun resultMessage_handlesEmptyResult() {
        assertEquals("已清除 3 条播放记录", HistoryCleanupLogic.resultMessage(3))
        assertEquals("没有符合条件的记录", HistoryCleanupLogic.resultMessage(0))
    }
}
