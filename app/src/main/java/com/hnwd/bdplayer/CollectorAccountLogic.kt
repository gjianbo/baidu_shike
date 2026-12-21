package com.hnwd.bdplayer

/** 分享下载的账号门禁：校验未收敛时既不算就绪，也不能判成失效。 */
internal enum class CollectorAccountGate { READY, CHECKING, MISSING }

/** 点「开始」时账号门禁的处置结果。 */
internal enum class CollectorStartOutcome { PROCEED, WAIT, ACCOUNT_CHANGED, LOGIN_REQUIRED }

/** 等待账号校验超时后的动作。 */
internal enum class CollectorWaitAction { OPEN, EXTEND, PROMPT }

internal object CollectorAccountLogic {

    /** 判定账号门禁；校验进行中优先，避免把「还没查完」当成「已失效」。 */
    fun gate(checking: Boolean, usable: Boolean): CollectorAccountGate = when {
        checking -> CollectorAccountGate.CHECKING
        usable -> CollectorAccountGate.READY
        else -> CollectorAccountGate.MISSING
    }

    /** 入队前再判一次：校验中先等，换了账号与没登录分开提示。 */
    fun startOutcome(
        gate: CollectorAccountGate,
        expectedAccount: String,
        currentAccount: String,
    ): CollectorStartOutcome = when (gate) {
        CollectorAccountGate.CHECKING -> CollectorStartOutcome.WAIT
        CollectorAccountGate.MISSING -> CollectorStartOutcome.LOGIN_REQUIRED
        CollectorAccountGate.READY ->
            if (expectedAccount.isNotEmpty() && expectedAccount == currentAccount) {
                CollectorStartOutcome.PROCEED
            } else {
                CollectorStartOutcome.ACCOUNT_CHANGED
            }
    }

    /** 等待超时后的处置；仍在校验时最多再等一轮。 */
    fun waitOutcome(gate: CollectorAccountGate, extended: Boolean): CollectorWaitAction = when (gate) {
        CollectorAccountGate.READY -> CollectorWaitAction.OPEN
        CollectorAccountGate.MISSING -> CollectorWaitAction.PROMPT
        CollectorAccountGate.CHECKING ->
            if (extended) CollectorWaitAction.PROMPT else CollectorWaitAction.EXTEND
    }
}
