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

/** Requests a fresh foreground snapshot without cancelling an in-flight UsageEvents read. */
internal fun runKeyguardUnlockRecovery(
    eligible: Boolean,
    requestForegroundRefresh: () -> Unit
) {
    if (eligible) requestForegroundRefresh()
}
