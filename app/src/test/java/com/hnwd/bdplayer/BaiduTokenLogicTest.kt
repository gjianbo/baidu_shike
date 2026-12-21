package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaiduTokenLogicTest {

    @Test
    fun `空 token 还有尝试次数时继续重试`() {
        assertTrue(BaiduTokenLogic.hasAttemptLeft(0))
        assertTrue(BaiduTokenLogic.hasAttemptLeft(BaiduTokenLogic.ATTEMPTS - 2))
        assertFalse(BaiduTokenLogic.hasAttemptLeft(BaiduTokenLogic.ATTEMPTS - 1))
    }

    @Test
    fun `重试间隔逐次拉长`() {
        assertEquals(300L, BaiduTokenLogic.nextDelayMs(0))
        assertEquals(600L, BaiduTokenLogic.nextDelayMs(1))
        assertTrue(BaiduTokenLogic.nextDelayMs(2) > BaiduTokenLogic.nextDelayMs(1))
    }

    @Test
    fun `总等待时长控制在几秒内`() {
        val total = (0 until BaiduTokenLogic.ATTEMPTS - 1).sumOf(BaiduTokenLogic::nextDelayMs)
        assertTrue("实际 $total ms", total <= 4_000L)
    }
}
