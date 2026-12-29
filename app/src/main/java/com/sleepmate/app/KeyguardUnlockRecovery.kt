package com.sleepmate.app

/** The protection session must still be active and eligible after keyguard dismissal. */
internal fun shouldRunKeyguardUnlockRecovery(
    protectionRunning: Boolean,
    protectionDesired: Boolean,
    screenInteractive: Boolean,
    protectionExecutionActive: Boolean,
    sleepAlreadyTriggered: Boolean
): Boolean = protectionRunning &&
    protectionDesired &&
    screenInteractive &&
    !protectionExecutionActive &&
    !sleepAlreadyTriggered

/** Requests a fresh screen/keyguard-state reconciliation after unlock. */
internal fun runKeyguardUnlockRecovery(
    eligible: Boolean,
    requestScreenStateRefresh: () -> Unit
) {
    if (eligible) requestScreenStateRefresh()
}
