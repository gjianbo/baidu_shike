package com.hnwd.bdplayer

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import androidx.core.content.edit

internal class Favorites(private val preferences: SharedPreferences) {
    fun all(): List<PanEntry> = runCatching {
        val array = JSONArray(preferences.getString(storageKey(), "[]") ?: "[]")
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            PanEntry(
                item.getString("gid"), item.getString("message"), item.getString("owner"),
                item.getString("file"), item.getString("name"), item.optString("path"),
                item.optString("size"), item.optBoolean("directory"),
                runCatching { EntryOrigin.valueOf(item.optString("origin", "GROUP")) }
                    .getOrDefault(EntryOrigin.GROUP),
                item.optString("md5"),
                modifiedAt = item.optLong("modifiedAt", 0),
            )
        }
    }.getOrDefault(emptyList())

    fun has(entry: PanEntry): Boolean = all().any { same(it, entry) }

    /** v0.2 批量收藏：返回新增数量（已存在的不重复添加）。 */
    fun addAll(entries: List<PanEntry>): Int {
        val items = all().toMutableList()
        var added = 0
        entries.forEach { entry ->
            if (items.none { same(it, entry) }) {
                items.add(0, entry)
                added++
            }
        }
        if (added > 0) save(items)
        return added
    }

    /** v0.2 批量取消收藏：返回移除数量。 */
    fun removeAll(entries: List<PanEntry>): Int {
        val items = all().toMutableList()
        var removed = 0
        entries.forEach { entry ->
            if (items.removeAll { same(it, entry) }) removed++
        }
        if (removed > 0) save(items)
        return removed
    }

    /**
     * 群组目录更新后，用新引用替换同 gid + path 的旧快照。
     *
     * 收藏存的是加星时的 msg_id / fs_id；群主重发目录后旧引用会失效（shareinfo 返回 -3）。
     * 用户手动从群组重新进入一次，就用这次的新引用把收藏修好，下次不再报错。
     * 只按 path 精确匹配，不按文件名猜；返回替换条数。
     */
    fun replaceByPath(fresh: PanEntry): Int {
        if (!fresh.directory || fresh.isDisk || fresh.provider != SourceProvider.BAIDU) return 0
        val items = all().toMutableList()
        var replaced = 0
        for (index in items.indices) {
            val old = items[index]
            if (old.directory && rawSourceId(old.gid) == rawSourceId(fresh.gid) &&
                sameFolderPath(old.path, fresh.path) && !same(old, fresh)
            ) {
                items[index] = fresh
                replaced++
            }
        }
        if (replaced > 0) save(items)
        return replaced
    }

    private fun save(items: List<PanEntry>) {
        val data = JSONArray()
        items.forEach {
            data.put(JSONObject()
                .put("gid", it.gid)
                .put("message", it.messageId)
                .put("owner", it.owner)
                .put("file", it.fileId)
                .put("name", it.name)
                .put("path", it.path)
                .put("size", it.size)
                .put("directory", it.directory)
                .put("origin", it.origin.name)
                .put("md5", it.md5)
                .put("modifiedAt", it.modifiedAt))
        }
        preferences.edit { putString(storageKey(), data.toString()) }
    }

    private fun storageKey() = AccountScope.key("favorites")

    private fun same(first: PanEntry, second: PanEntry): Boolean =
        first.origin == second.origin && first.gid == second.gid &&
            first.messageId == second.messageId && first.fileId == second.fileId
}
