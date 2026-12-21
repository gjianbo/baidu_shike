package com.hnwd.bdplayer

import org.junit.Assert.assertEquals
import org.junit.Test

class CollectorAccountLogicTest {

    @Test
    fun `校验进行中优先判成校验中，不被当成失效`() {
        assertEquals(CollectorAccountGate.CHECKING, CollectorAccountLogic.gate(checking = true, usable = false))
        assertEquals(CollectorAccountGate.CHECKING, CollectorAccountLogic.gate(checking = true, usable = true))
    }

    @Test
    fun `校验结束后按账号可用性判定`() {
        assertEquals(CollectorAccountGate.READY, CollectorAccountLogic.gate(checking = false, usable = true))
        assertEquals(CollectorAccountGate.MISSING, CollectorAccountLogic.gate(checking = false, usable = false))
    }

    @Test
    fun `校验中点开始只排队，不判失效`() {
        assertEquals(
            CollectorStartOutcome.WAIT,
            CollectorAccountLogic.startOutcome(CollectorAccountGate.CHECKING, "100", ""),
        )
    }

    @Test
    fun `账号一致才入队`() {
        assertEquals(
            CollectorStartOutcome.PROCEED,
            CollectorAccountLogic.startOutcome(CollectorAccountGate.READY, "100", "100"),
        )
    }

    @Test
    fun `账号被切换与登录失效分开提示`() {
        assertEquals(
            CollectorStartOutcome.ACCOUNT_CHANGED,
            CollectorAccountLogic.startOutcome(CollectorAccountGate.READY, "100", "200"),
        )
        assertEquals(
            CollectorStartOutcome.LOGIN_REQUIRED,
            CollectorAccountLogic.startOutcome(CollectorAccountGate.MISSING, "100", ""),
        )
    }

    @Test
    fun `校验还没跑完时超时先续等一轮`() {
        assertEquals(
            CollectorWaitAction.EXTEND,
            CollectorAccountLogic.waitOutcome(CollectorAccountGate.CHECKING, extended = false),
        )
        assertEquals(
            CollectorWaitAction.PROMPT,
            CollectorAccountLogic.waitOutcome(CollectorAccountGate.CHECKING, extended = true),
        )
    }

    @Test
    fun `账号就绪直接开下载页，确认没账号则提示重试`() {
        assertEquals(
            CollectorWaitAction.OPEN,
            CollectorAccountLogic.waitOutcome(CollectorAccountGate.READY, extended = false),
        )
        assertEquals(
            CollectorWaitAction.PROMPT,
            CollectorAccountLogic.waitOutcome(CollectorAccountGate.MISSING, extended = false),
        )
    }
}
