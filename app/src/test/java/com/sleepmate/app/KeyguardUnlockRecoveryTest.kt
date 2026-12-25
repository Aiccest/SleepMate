package com.sleepmate.app

import org.junit.Assert.assertEquals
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
}
