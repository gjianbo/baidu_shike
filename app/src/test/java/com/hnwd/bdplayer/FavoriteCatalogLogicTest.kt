package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收藏页「目录」页签的回归钉子：来源即收藏，联系人不得混入；分组顺序固定；
 * 移除后首页与当前浏览来源的回退不能把用户丢到空白页。
 */
class FavoriteCatalogLogicTest {

    private val group = ShareSource("12345", "IT视频学习网", kind = SourceKind.GROUP)
    private val contact = ShareSource("contact-678", "张三", kind = SourceKind.CONTACT)
    private val baiduDir = ShareSource(directorySourceId("/课程资料/2026"), "课程资料", kind = SourceKind.DIRECTORY)
    private val quarkDir = ShareSource(
        "quark:abcd1234", "摄影课程", provider = SourceProvider.QUARK, kind = SourceKind.DIRECTORY,
    )

    @Test
    fun `联系人不出现在收藏目录里`() {
        val dirs = favoriteDirectories(listOf(group, contact, baiduDir, quarkDir))
        assertTrue(dirs.none { it.id == contact.id })
        assertEquals(listOf(group.id, baiduDir.id, quarkDir.id), dirs.map { it.id })
    }

    @Test
    fun `同一来源重复存也只出现一次`() {
        val dirs = favoriteDirectories(listOf(group, group, baiduDir))
        assertEquals(listOf(group.id, baiduDir.id), dirs.map { it.id })
    }

    @Test
    fun `分组固定群组在前网盘目录在后`() {
        // 组内保持来源原有顺序，不按名称或网盘重排。
        val sections = favoriteDirectorySections(listOf(group, baiduDir, quarkDir, contact))
        assertEquals(listOf("群组", "网盘目录"), sections.map { it.heading })
        assertEquals(listOf(group.id), sections[0].members.map { it.id })
        assertEquals(listOf(baiduDir.id, quarkDir.id), sections[1].members.map { it.id })
    }

    @Test
    fun `只有一类目录时空分组不出现`() {
        val onlyGroups = favoriteDirectorySections(listOf(group, contact))
        assertEquals(listOf("群组"), onlyGroups.map { it.heading })
        val onlyDirs = favoriteDirectorySections(listOf(quarkDir))
        assertEquals(listOf("网盘目录"), onlyDirs.map { it.heading })
    }

    @Test
    fun `移除的不是当前首页目录时首页不受影响`() {
        assertEquals(
            group.id,
            nextHomeAfterRemove(listOf(group, baiduDir), group.id, baiduDir.id),
        )
    }

    @Test
    fun `移除当前首页目录时回退到剩下第一个`() {
        assertEquals(
            baiduDir.id,
            nextHomeAfterRemove(listOf(baiduDir, quarkDir), group.id, group.id),
        )
    }

    @Test
    fun `移除最后一个目录后首页为空`() {
        assertEquals("", nextHomeAfterRemove(emptyList(), group.id, group.id))
        assertEquals("", nextHomeAfterRemove(listOf(contact), group.id, group.id))
    }

    @Test
    fun `移除的不是当前浏览来源时来源不变`() {
        assertEquals(group.id, nextActiveAfterRemove(listOf(group, baiduDir), group.id, baiduDir.id))
    }

    @Test
    fun `移除当前浏览来源时切到剩下第一个`() {
        assertEquals(baiduDir.id, nextActiveAfterRemove(listOf(baiduDir), group.id, group.id))
        assertEquals("", nextActiveAfterRemove(emptyList(), group.id, group.id))
    }
}
