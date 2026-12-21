package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareNameLogicTest {

    @Test
    fun `话题标签和尾部数字 id 一起清掉`() {
        assertEquals(
            "卖不出去的伞.mp4",
            ShareNameLogic.shareFileName(
                "卖不出去的伞 #商业思维 #生意经#金点子#开店创业 [7700206785436732699].mp4",
            ),
        )
    }

    @Test
    fun `URL 和尾部 id 清掉后不留下悬空分隔符`() {
        assertEquals(
            "boDi.mp4",
            ShareNameLogic.shareFileName("boDi - https://t.co/tRBlljTYUC [2128364729395732480].mp4"),
        )
    }

    @Test
    fun `平台前缀去掉`() {
        assertEquals("标题.mp4", ShareNameLogic.shareFileName("抖音 - 标题 #话题.mp4"))
    }

    @Test
    fun `分享名去掉语义括号 id`() {
        assertEquals(
            "历史九大遗憾，哪一个最让你意难平？.mp4",
            ShareNameLogic.shareFileName("历史九大遗憾，哪一个最让你意难平？[BV1DHsj6bEXT_p1].mp4"),
        )
    }

    @Test
    fun `C 井号这类标题不被当成话题`() {
        assertEquals("C#教程.mp4", ShareNameLogic.shareFileName("C#教程.mp4"))
    }

    @Test
    fun `没有已知扩展名时不误删点号后的数字`() {
        assertEquals("2024.12.06", ShareNameLogic.shareFileName("2024.12.06"))
    }

    @Test
    fun `长标题截断后展示名带省略号`() {
        val raw = "标题".repeat(40) + ".mp4"
        val display = ShareNameLogic.shareDisplayName(raw)
        val file = ShareNameLogic.shareFileName(raw)
        assertTrue(display.endsWith("…"))
        assertEquals(ShareNameLogic.MAX_BASE + 4, file.length)
        assertFalse(display.contains(".mp4"))
    }

    @Test
    fun `空标题有兜底名`() {
        assertEquals("分享视频.mp4", ShareNameLogic.shareFileName("  .mp4"))
        assertEquals("分享视频", ShareNameLogic.shareDisplayName(""))
    }

    @Test
    fun `非法字符替换成下划线`() {
        assertEquals("a_b_c.mp4", ShareNameLogic.shareFileName("a/b:c.mp4"))
    }
}
