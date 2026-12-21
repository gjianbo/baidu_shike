package com.hnwd.bdplayer

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收藏目录引用刷新：群主重发目录后，旧 msg_id / fs_id 失效，
 * 用户手动从群组进入一次，就要用新引用替换同 gid + path 的旧快照。
 */
class FavoritesReplaceTest {

    private class MemoryPrefs : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()

        override fun getString(key: String, defValue: String?): String? =
            values[key] as? String ?: defValue

        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST")
            (values[key] as? MutableSet<String>) ?: defValues

        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue

        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue

        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clear = false

            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) =
                apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { removals.add(key) }
            override fun clear() = apply { clear = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clear) values.clear()
                removals.forEach(values::remove)
                values.putAll(pending)
            }
        }
    }

    private fun folder(
        path: String,
        messageId: String = "m1",
        fileId: String = "f1",
        gid: String = "1001",
        origin: EntryOrigin = EntryOrigin.GROUP,
    ) = PanEntry(
        gid = gid,
        messageId = messageId,
        owner = "1001",
        fileId = fileId,
        name = path.trimEnd('/').substringAfterLast('/'),
        path = path,
        size = "",
        directory = true,
        origin = origin,
    )

    @Test
    fun `同 gid 同 path 的新引用替换旧快照`() {
        val favorites = Favorites(MemoryPrefs())
        favorites.addAll(listOf(folder("/课程A", messageId = "m1", fileId = "f1")))

        val replaced = favorites.replaceByPath(folder("/课程A/", messageId = "m2", fileId = "f2"))

        assertEquals(1, replaced)
        val saved = favorites.all().single()
        assertEquals("m2", saved.messageId)
        assertEquals("f2", saved.fileId)
    }

    @Test
    fun `path 不同不替换`() {
        val favorites = Favorites(MemoryPrefs())
        favorites.addAll(listOf(folder("/课程A")))

        assertEquals(0, favorites.replaceByPath(folder("/课程B", messageId = "m2", fileId = "f2")))
        assertEquals("m1", favorites.all().single().messageId)
    }

    @Test
    fun `网盘目录和普通文件不参与替换`() {
        val favorites = Favorites(MemoryPrefs())
        favorites.addAll(listOf(folder("/课程A")))

        assertEquals(
            0,
            favorites.replaceByPath(
                folder("/课程A", messageId = "m2", fileId = "f2", gid = "", origin = EntryOrigin.DISK),
            ),
        )
        assertEquals(
            0,
            favorites.replaceByPath(
                folder("/课程A", messageId = "m2", fileId = "f2").copy(directory = false),
            ),
        )
        assertEquals("m1", favorites.all().single().messageId)
    }

    @Test
    fun `同一 path 的多条旧收藏一起替换`() {
        val favorites = Favorites(MemoryPrefs())
        favorites.addAll(
            listOf(
                folder("/课程A", messageId = "m1", fileId = "f1"),
                folder("/课程A", messageId = "m2", fileId = "f2"),
            ),
        )

        assertEquals(
            2,
            favorites.replaceByPath(folder("/课程A", messageId = "m3", fileId = "f3")),
        )
        assertTrue(favorites.all().all { it.messageId == "m3" && it.fileId == "f3" })
    }
}
