package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyguardUnlockRecoveryTest {
    @Test
    fun eligibleUnlockRequestsOneRefreshWithoutInvalidatingOrRestartingTheMonitor() {
        var refreshRequests = 0

        runKeyguardUnlockRecovery(
            eligible = true,
            requestScreenStateRefresh = { refreshRequests++ }
        )

        assertEquals(1, refreshRequests)
    }

    @Test
    fun ineligibleUnlockDoesNotRequestARefresh() {
        var refreshRequests = 0

        runKeyguardUnlockRecovery(
            eligible = false,
            requestScreenStateRefresh = { refreshRequests++ }
        )

        assertEquals(0, refreshRequests)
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
