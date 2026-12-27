package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyguardUnlockRecoveryTest {
    @Test
    fun eligibleUnlockInvalidatesThenMarksUnknownThenReconciles() {
        val calls = mutableListOf<String>()

        runKeyguardUnlockRecovery(
            eligible = true,
            invalidateForeground = { calls += "invalidate" },
            markForegroundUnknown = { calls += "unknown" },
            reconcileForeground = { calls += "reconcile" }
        )

        assertEquals(listOf("invalidate", "unknown", "reconcile"), calls)
    }

    @Test
    fun ineligibleUnlockDoesNothing() {
        val calls = mutableListOf<String>()

        runKeyguardUnlockRecovery(
            eligible = false,
            invalidateForeground = { calls += "invalidate" },
            markForegroundUnknown = { calls += "unknown" },
            reconcileForeground = { calls += "reconcile" }
        )

        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun unlockRecoveryRequiresEveryProtectionEligibilityCondition() {
        assertTrue(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = true,
                protectionDesired = true,
                screenInteractive = true,
                protectionExecutionActive = false,
                sleepAlreadyTriggered = false
            )
        )
        assertFalse(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = false,
                protectionDesired = true,
                screenInteractive = true,
                protectionExecutionActive = false,
                sleepAlreadyTriggered = false
            )
        )
        assertFalse(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = true,
                protectionDesired = false,
                screenInteractive = true,
                protectionExecutionActive = false,
                sleepAlreadyTriggered = false
            )
        )
        assertFalse(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = true,
                protectionDesired = true,
                screenInteractive = false,
                protectionExecutionActive = false,
                sleepAlreadyTriggered = false
            )
        )
        assertFalse(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = true,
                protectionDesired = true,
                screenInteractive = true,
                protectionExecutionActive = true,
                sleepAlreadyTriggered = false
            )
        )
        assertFalse(
            shouldRunKeyguardUnlockRecovery(
                protectionRunning = true,
                protectionDesired = true,
                screenInteractive = true,
                protectionExecutionActive = false,
                sleepAlreadyTriggered = true
            )
        )
    }

}
