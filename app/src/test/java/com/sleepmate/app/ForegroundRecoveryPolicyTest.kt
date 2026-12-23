package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundRecoveryPolicyTest {
    @Test
    fun lifecycleEventMustNotPrecedeRecoveryWait() {
        assertFalse(isForegroundLifecycleEventFresh(9_999L, 10_000L))
        assertTrue(isForegroundLifecycleEventFresh(10_000L, 10_000L))
        assertTrue(isForegroundLifecycleEventFresh(10_001L, 10_000L))
    }

    @Test
    fun selectedAppVisibleInRecoveredHistoryIsAcceptedImmediately() {
        assertTrue(shouldResolveForegroundRecoveryWait(true, false, true))
    }

    @Test
    fun oldNonTargetHistoryWaitsForFreshLifecycleEvent() {
        assertFalse(shouldResolveForegroundRecoveryWait(false, false, true))
    }

    @Test
    fun freshLifecycleEventResolvesVisibleNonTargetHistory() {
        assertTrue(shouldResolveForegroundRecoveryWait(false, true, true))
    }

    @Test
    fun noVisibleActivityRemainsUnresolvedEvenAfterLifecycleEvent() {
        assertFalse(shouldResolveForegroundRecoveryWait(null, true, false))
    }
}
