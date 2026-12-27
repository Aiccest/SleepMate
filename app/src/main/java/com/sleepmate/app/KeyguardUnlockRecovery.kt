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

/** Runs the unlock recovery steps only when the protection session is still eligible. */
internal fun runKeyguardUnlockRecovery(
    eligible: Boolean,
    invalidateForeground: () -> Unit,
    markForegroundUnknown: () -> Unit,
    reconcileForeground: () -> Unit
) {
    if (!eligible) return
    invalidateForeground()
    markForegroundUnknown()
    reconcileForeground()
}
