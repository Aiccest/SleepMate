package com.sleepmate.app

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
