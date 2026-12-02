package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 统一解析浮条的纯逻辑：阶段文案、百分比边界、短任务不闪。 */
class MediaLoadLogicTest {

    @Test
    fun resolvingAndOpeningHaveStableWording() {
        assertEquals("正在解析地址…", loadStageText(LoadStage.RESOLVING))
        assertEquals("正在打开…", loadStageText(LoadStage.OPENING))
    }

    @Test
    fun downloadingWithoutContentLengthReportsLoadedSizeOnly() {
        assertEquals("正在下载…", loadStageText(LoadStage.DOWNLOADING, done = 0, total = 0))
        assertEquals("正在下载 820 KB", loadStageText(LoadStage.DOWNLOADING, done = 840_000, total = 0))
    }

    @Test
    fun downloadingWithContentLengthReportsPercentAndBothSizes() {
        // 12.4 MB / 36.4 MB = 34%
        val text = loadStageText(LoadStage.DOWNLOADING, done = 13_002_342, total = 38_164_480)
        assertEquals("正在下载 34% · 12.4 MB / 36.4 MB", text)
    }

    @Test
    fun percentIsUnknownWithoutTotalAndClampedAtHundred() {
        assertEquals(-1, loadPercent(done = 10, total = 0))
        assertEquals(-1, loadPercent(done = -1, total = 100))
        assertEquals(0, loadPercent(done = 0, total = 100))
        assertEquals(100, loadPercent(done = 250, total = 100))
        assertEquals(50, loadPercent(done = 50, total = 100))
    }

    @Test
    fun sizeTextSwitchesUnitsAtBoundaries() {
        assertEquals("512 B", loadSizeText(512))
        assertEquals("1 KB", loadSizeText(1024))
        assertEquals("1.0 MB", loadSizeText(1_048_576))
        assertEquals("1.00 GB", loadSizeText(1_073_741_824))
        assertEquals("0 B", loadSizeText(-5))
    }

    /** 地址缓存命中通常 200ms 内结束，浮条不能闪一下。 */
    @Test
    fun shortTasksStayInvisibleUntilDelayThreshold() {
        assertFalse(loadShouldShow(0))
        assertFalse(loadShouldShow(LOAD_STRIP_DELAY_MS - 1))
        assertTrue(loadShouldShow(LOAD_STRIP_DELAY_MS))
        assertTrue(loadShouldShow(3_000))
    }

    /** 阶段快照的默认值必须是「正在解析」，避免调用方忘了设阶段就显示成下载。 */
    @Test
    fun newLoadStartsAtResolvingStage() {
        val load = MediaLoad(name = "第一课.pdf", key = "k")
        assertEquals(LoadStage.RESOLVING, load.stage)
        assertEquals("正在解析地址…", loadStageText(load.stage, load.done, load.total))
    }
}
