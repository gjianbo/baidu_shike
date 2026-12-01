package com.hnwd.bdplayer

import android.content.SharedPreferences
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioHistoryDeletionTest {
    private val entry = PanEntry("group", "message", "owner", "file", "lesson.mp3", "", "", false)
    private val other = entry.copy(fileId = "other")

    @Test
    fun historyRestoresFileModifiedTimeSeparatelyFromPlaybackTime() {
        val prefs = MemoryPreferences()
        val dated = entry.copy(modifiedAt = 1_760_000_000L)
        val history = AudioHistory(prefs, "account")
        history.begin(dated).save(120, false, 600)
        history.begin(other).save(45, false, 600)

        val restored = AudioHistory(prefs, "account")
        assertEquals(dated.modifiedAt, restored.find(dated)?.entry?.modifiedAt)
        assertEquals(0L, restored.find(other)?.entry?.modifiedAt)
        assertEquals(120, restored.find(dated)?.seconds)
    }

    @Test
    fun deletingOneLessonStopsItsCurrentRecordingAndAllowsReopening() {
        val store = AudioHistory(MemoryPreferences())
        val history = store.scoped("account")
        val current = history.begin(entry)
        current.save(120, false, 600)
        history.begin(other).save(45, false, 600)
        store.scoped("other-account").begin(entry).save(60, false, 600)

        history.remove(entry)
        current.save(125, false, 600)

        assertFalse(AudioHistory.canResumeRecording(current.id))
        assertNull(history.find(entry))
        assertEquals(45, history.find(other)?.seconds)
        assertEquals(60, store.scoped("other-account").find(entry)?.seconds)

        history.begin(entry).save(5, false, 600)
        assertEquals(5, history.find(entry)?.seconds)
    }

    @Test
    fun deletingVideoRemovesBothResumeKeysAndRejectsLateSave() {
        val progress = MemoryPreferences()
        val history = AudioHistory(MemoryPreferences(), "account")
        val video = entry.copy(name = "lesson.mp4")
        val recording = history.begin(video)
        val legacy = AccountScope.key("group:message:file", "account")
        val current = AccountScope.key(entryKey(video), "account")
        progress.edit().putLong(legacy, 90_000L).apply()
        assertEquals(90_000L, recording.videoPosition(progress))
        recording.saveVideo(progress, 120_000L, false, 600)
        progress.edit().putLong(legacy, 90_000L).apply()

        history.remove(video, progress)
        recording.saveVideo(progress, 125_000L, false, 600)

        assertNull(history.find(video))
        assertFalse(progress.contains(current))
        assertFalse(progress.contains(legacy))
        assertEquals(0L, history.begin(video).videoPosition(progress))
    }

    @Test
    fun clearingHistoryStopsExistingRecordingsOnlyForThatAccount() {
        val store = AudioHistory(MemoryPreferences())
        val history = store.scoped("account")
        val current = history.begin(entry)
        val otherAccount = store.scoped("other-account").begin(other)
        current.save(120, false, 600)

        history.clear()
        current.save(125, false, 600)
        otherAccount.save(60, false, 600)

        assertNull(history.find(entry))
        assertEquals(60, store.scoped("other-account").find(other)?.seconds)
    }

    @Test
    fun pruneBefore_removesRecordsAtOrBeforeCutoffOnlyForCurrentAccount() {
        val prefs = MemoryPreferences()
        val history = AudioHistory(prefs, "account")
        val old = entry.copy(fileId = "old")
        val boundary = entry.copy(fileId = "boundary")
        val recent = entry.copy(fileId = "recent")
        val now = System.currentTimeMillis()
        val cutoff = HistoryCleanupLogic.cutoff(now, HistoryCleanupRange.WEEK)
        history.begin(old).save(120, false, 600)
        history.begin(boundary).save(120, false, 600)
        history.begin(recent).save(120, false, 600)
        val otherOld = entry.copy(fileId = "other-old")
        val other = AudioHistory(prefs, "other-account")
        other.begin(otherOld).save(120, false, 600)
        backdate(prefs, "account", "old", cutoff - 1)
        backdate(prefs, "account", "boundary", cutoff)
        backdate(prefs, "other-account", "other-old", cutoff - 1)

        val removed = history.pruneBefore(cutoff)

        assertEquals(2, removed)
        assertNull(history.find(old))
        assertNull(history.find(boundary))
        assertEquals(120, history.find(recent)?.seconds)
        assertEquals(120, other.find(otherOld)?.seconds)
    }

    @Test
    fun pruneBefore_removesVideoResumePointsOnlyForDeletedEntries() {
        val progress = MemoryPreferences()
        val prefs = MemoryPreferences()
        val history = AudioHistory(prefs, "account")
        val old = entry.copy(name = "old.mp4", fileId = "old-file")
        val kept = entry.copy(name = "kept.mp4", fileId = "kept-file")
        history.begin(old).saveVideo(progress, 90_000L, false, 600)
        history.begin(kept).saveVideo(progress, 120_000L, false, 600)
        val oldLegacy = AccountScope.key("group:message:old-file", "account")
        val keptLegacy = AccountScope.key("group:message:kept-file", "account")
        progress.edit().putLong(oldLegacy, 90_000L).apply()
        progress.edit().putLong(keptLegacy, 120_000L).apply()
        val cutoff = HistoryCleanupLogic.cutoff(System.currentTimeMillis(), HistoryCleanupRange.WEEK)
        backdate(prefs, "account", "old-file", cutoff - 1)

        val removed = history.pruneBefore(cutoff, progress)

        assertEquals(1, removed)
        assertNull(history.find(old))
        assertEquals(120, history.find(kept)?.seconds)
        assertFalse(progress.contains(AccountScope.key(entryKey(old), "account")))
        assertFalse(progress.contains(oldLegacy))
        assertTrue(progress.contains(AccountScope.key(entryKey(kept), "account")))
        assertTrue(progress.contains(keptLegacy))
    }

    @Test
    fun pruneBefore_stopsRecordingsOnlyForDeletedEntries() {
        val prefs = MemoryPreferences()
        val history = AudioHistory(prefs, "account")
        val doomed = entry.copy(fileId = "doomed")
        val kept = entry.copy(fileId = "kept")
        val doomedRecording = history.begin(doomed)
        val keptRecording = history.begin(kept)
        doomedRecording.save(45, false, 600)
        keptRecording.save(120, false, 600)
        val cutoff = HistoryCleanupLogic.cutoff(System.currentTimeMillis(), HistoryCleanupRange.WEEK)
        backdate(prefs, "account", "doomed", 1L)

        val removed = history.pruneBefore(cutoff)

        assertEquals(1, removed)
        assertFalse(AudioHistory.canResumeRecording(doomedRecording.id))
        assertTrue(AudioHistory.canResumeRecording(keptRecording.id))
        doomedRecording.save(125, false, 600)
        keptRecording.save(130, false, 600)
        assertNull(history.find(doomed))
        assertEquals(130, history.find(kept)?.seconds)
    }

    @Test
    fun pruneBefore_allRangeClearsCurrentAccountOnly() {
        val prefs = MemoryPreferences()
        val history = AudioHistory(prefs, "account")
        history.begin(entry).save(120, false, 600)
        history.begin(other).save(45, false, 600)
        val otherAccount = AudioHistory(prefs, "other-account")
        otherAccount.begin(entry).save(60, false, 600)
        backdate(prefs, "account", "file", 0L)

        val removed = history.pruneBefore(Long.MAX_VALUE)

        assertEquals(2, removed)
        assertNull(history.find(entry))
        assertNull(history.find(other))
        assertEquals(60, otherAccount.find(entry)?.seconds)
    }

    /** 只改真实写入的 JSON 里的 updatedAt，其余字段格式由 writeBucket 保证。 */
    private fun backdate(prefs: MemoryPreferences, account: String, fileId: String, updatedAt: Long) {
        val key = AccountScope.key("group", account)
        val array = JSONArray(prefs.getString(key, "[]")!!)
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            if (item.getString("file") == fileId) item.put("updatedAt", updatedAt)
        }
        prefs.edit().putString(key, array.toString()).apply()
    }

    @Test
    fun pruneBefore_allRangeClearsOrphanedResumePointsWithNoHistory() {
        val progress = MemoryPreferences()
        val history = AudioHistory(MemoryPreferences(), "account")
        val video = entry.copy(name = "lesson.mp4")
        val currentKey = AccountScope.key(entryKey(video), "account")
        val legacyKey = AccountScope.key("group:message:file", "account")
        val otherKey = AccountScope.key(entryKey(video), "other-account")
        progress.edit().putLong(currentKey, 60_000L).putLong(legacyKey, 60_000L)
            .putLong(otherKey, 120_000L).apply()
        val active = history.begin(video)

        assertEquals(0, history.pruneBefore(Long.MAX_VALUE, progress))
        active.saveVideo(progress, 65_000L, false, 600)

        assertFalse(progress.contains(currentKey))
        assertFalse(progress.contains(legacyKey))
        assertNull(history.find(video))
        assertEquals(120_000L, progress.getLong(otherKey, 0L))
    }

    private class MemoryPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any>()
        private val listeners = mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll() = values.toMap()
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
        override fun contains(key: String) = key in values
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = error("Unexpected set read")
        override fun getInt(key: String, defValue: Int) = error("Unexpected int read")
        override fun getFloat(key: String, defValue: Float) = error("Unexpected float read")
        override fun getBoolean(key: String, defValue: Boolean) = error("Unexpected boolean read")
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.add(listener)
        }
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
            listeners.remove(listener)
        }

        override fun edit() = object : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            override fun putString(key: String, value: String?) = apply { changes[key] = value }
            override fun putLong(key: String, value: Long) = apply { changes[key] = value }
            override fun remove(key: String) = apply { changes[key] = null }
            override fun putStringSet(key: String, values: MutableSet<String>?) = error("Unexpected set write")
            override fun putInt(key: String, value: Int) = error("Unexpected int write")
            override fun putFloat(key: String, value: Float) = error("Unexpected float write")
            override fun putBoolean(key: String, value: Boolean) = error("Unexpected boolean write")
            override fun clear() = error("Unexpected preferences clear")
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                changes.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                    listeners.forEach { it.onSharedPreferenceChanged(this@MemoryPreferences, key) }
                }
            }
        }
    }
}
