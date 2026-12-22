package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSessionTest {
    @Test
    fun quarkIdentityIgnoresCookieOrderAndRotatingPuus() {
        val id = TransferSession.quarkSessionId("__pus=session-a; __puus=cdn-a; unrelated=before")
        assertEquals(id, TransferSession.quarkSessionId("unrelated=after; __puus=cdn-a; __pus=session-a"))
        assertEquals(64, id?.length)
        assertNotEquals(id, TransferSession.quarkSessionId("__pus=session-b; __puus=cdn-a"))
        // __puus 会被夸克接口轮换，不能算进账号身份
        assertEquals(id, TransferSession.quarkSessionId("__pus=session-a; __puus=cdn-b"))
        assertEquals(id, TransferSession.quarkSessionId("__pus=session-a"))
        assertNull(TransferSession.quarkSessionId("__pus=; unrelated=after"))
    }

    @Test
    fun quarkIdentityFallsBackToPuusWhenNoLoginCredential() {
        val id = TransferSession.quarkSessionId("__puus=cdn-a; unrelated=1")
        assertEquals(id, TransferSession.quarkSessionId("unrelated=1; __puus=cdn-a"))
        assertNotEquals(id, TransferSession.quarkSessionId("__puus=cdn-b"))
    }

    @Test
    fun legacyQuarkIdStillAcceptedForStoredTasks() {
        val cookie = "__pus=session-a; __puus=cdn-a"
        val legacy = TransferSession.legacyQuarkSessionId(cookie)
        val current = TransferSession.quarkSessionId(cookie)
        assertNotEquals(legacy, current)
        // 旧算法下 __puus 一轮换 id 就变，正是误报「账号已切换」的来源
        assertNotEquals(legacy, TransferSession.legacyQuarkSessionId("__pus=session-a; __puus=cdn-b"))
        // 升级前存下的 viewer 用旧算法，账号没换时仍应放行
        TransferSession.requireAccount(SourceProvider.QUARK, legacy.orEmpty(), current.orEmpty(), legacy)
        assertTrue(runCatching {
            TransferSession.requireAccount(SourceProvider.QUARK, "someone-else", current.orEmpty(), legacy)
        }.exceptionOrNull() is TransferSession.Failure)
    }

    @Test
    fun accountCheckRejectsBlankAndDifferentIdentities() {
        for (provider in SourceProvider.entries) {
            TransferSession.requireAccount(provider, "account-a", "account-a")
            assertTrue(runCatching {
                TransferSession.requireAccount(provider, "account-a", "account-b")
            }.exceptionOrNull() is TransferSession.Failure)
            assertTrue(runCatching {
                TransferSession.requireAccount(provider, "", "")
            }.exceptionOrNull() is TransferSession.Failure)
        }
    }
}
