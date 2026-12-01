package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateEntryLogicTest {

    @Test
    fun `new entries win over known content`() {
        val state = updateBannerState(pendingCount = 3, knownCount = 12, group = true, kindLabel = "群组")
        assertTrue(state.visible)
        assertEquals("有 3 项更新", state.title)
        assertEquals("群组 · 待查看", state.meta)
    }

    @Test
    fun `single new entry uses singular-safe count`() {
        val state = updateBannerState(pendingCount = 1, knownCount = 0, group = false, kindLabel = "网盘目录")
        assertTrue(state.visible)
        assertEquals("有 1 项更新", state.title)
        assertEquals("网盘目录 · 待查看", state.meta)
    }

    @Test
    fun `group with known content keeps entry without count`() {
        val state = updateBannerState(pendingCount = 0, knownCount = 5, group = true, kindLabel = "群组")
        assertTrue(state.visible)
        assertEquals("最近更新", state.title)
        assertEquals("群组 · 5 条", state.meta)
    }

    @Test
    fun `group without any recent content hides entry`() {
        val state = updateBannerState(pendingCount = 0, knownCount = 0, group = true, kindLabel = "群组")
        assertFalse(state.visible)
        assertEquals("", state.title)
        assertEquals("", state.meta)
    }

    @Test
    fun `directory source stays hidden when nothing is new`() {
        val state = updateBannerState(pendingCount = 0, knownCount = 8, group = false, kindLabel = "网盘目录")
        assertFalse(state.visible)
        assertEquals("", state.title)
    }

    @Test
    fun `directory source shows count for new entries`() {
        val state = updateBannerState(pendingCount = 7, knownCount = 0, group = false, kindLabel = "网盘目录")
        assertTrue(state.visible)
        assertEquals("有 7 项更新", state.title)
        assertEquals("网盘目录 · 待查看", state.meta)
    }

    @Test
    fun `missing kind label keeps meta without dangling separator`() {
        val pending = updateBannerState(pendingCount = 2, knownCount = 0, group = true, kindLabel = "")
        assertEquals("待查看", pending.meta)
        val known = updateBannerState(pendingCount = 0, knownCount = 4, group = true, kindLabel = "")
        assertEquals("4 条", known.meta)
    }
}
