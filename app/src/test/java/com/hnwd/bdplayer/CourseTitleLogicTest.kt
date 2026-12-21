package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Test

class CourseTitleLogicTest {

    @Test
    fun `去掉常见媒体扩展名`() {
        assertEquals("第1讲", courseDisplayName("第1讲.mp4"))
        assertEquals("第1讲", courseDisplayName("第1讲.MP3"))
        assertEquals("第1讲", courseDisplayName("第1讲.m4a"))
    }

    @Test
    fun `去掉尾部纯数字文件 id`() {
        assertEquals(
            "卖不出去的伞 #商业思维",
            courseDisplayName("卖不出去的伞 #商业思维 [7700206785436732699].mp4"),
        )
    }

    @Test
    fun `有语义的括号 id 保留`() {
        assertEquals(
            "历史九大遗憾 [BV1DHsj6bEXT_p1]",
            courseDisplayName("历史九大遗憾 [BV1DHsj6bEXT_p1].mp4"),
        )
    }

    @Test
    fun `标题内部的点号不被误删`() {
        assertEquals("v1.2 课程", courseDisplayName("v1.2 课程.mp4"))
    }

    @Test
    fun `空白标题保持空白`() {
        assertEquals("", courseDisplayName("   "))
    }
}
