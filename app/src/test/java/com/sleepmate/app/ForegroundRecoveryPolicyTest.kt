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
    fun serviceCreationGraceAcceptsJustPrecedingLifecycleEvent() {
        val serviceCreatedAt = 10_000L
        val waitingStartedAt = serviceCreatedAt - 1_000L
        assertTrue(isForegroundLifecycleEventFresh(9_000L, waitingStartedAt))
        assertFalse(isForegroundLifecycleEventFresh(8_999L, waitingStartedAt))
    }

    @Test
    fun selectedAppVisibleInRecoveredHistoryIsAcceptedImmediately() {
        assertTrue(shouldResolveForegroundRecoveryWait(true, false, true))
    }

    @Test
    fun visibleNonTargetHistoryResolvesImmediatelyAsNotVisible() {
        assertTrue(shouldResolveForegroundRecoveryWait(false, false, true))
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
