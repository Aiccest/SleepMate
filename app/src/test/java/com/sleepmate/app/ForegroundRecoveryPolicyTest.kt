package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundRecoveryPolicyTest {
    @Test
    fun oldNonTargetHistoryWaitsForFreshForegroundEvidence() {
        assertTrue(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = false,
                latestResumedEventTimestamp = 8_999L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun immediatelyPrecedingNonTargetResumeIsAcceptedAsCurrentEvidence() {
        assertFalse(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = false,
                latestResumedEventTimestamp = 9_933L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun preCreationResumeAtGraceBoundaryIsAccepted() {
        assertFalse(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = false,
                latestResumedEventTimestamp =
                    10_000L - RECOVERED_FOREGROUND_PRE_CREATION_GRACE_MS,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun preCreationResumeOlderThanGraceBoundaryIsDeferred() {
        assertTrue(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = false,
                latestResumedEventTimestamp =
                    10_000L - RECOVERED_FOREGROUND_PRE_CREATION_GRACE_MS - 1L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun selectedAppCanBeRecoveredFromHistoryWhenAlreadyResumed() {
        assertFalse(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = true,
                latestResumedEventTimestamp = 8_000L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun nonTargetResumeAtOrAfterServiceCreationIsFreshEvidence() {
        assertFalse(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = true,
                selectedAppVisible = false,
                latestResumedEventTimestamp = 10_000L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun ordinaryServiceStartDoesNotUseRecoveryDeferral() {
        assertFalse(
            shouldDeferRecoveredNonTargetForeground(
                isServiceRecovery = false,
                selectedAppVisible = false,
                latestResumedEventTimestamp = 8_000L,
                serviceCreatedAtWallTimeMs = 10_000L
            )
        )
    }

    @Test
    fun recoveryWaitRequiresLifecycleEventAfterWaitStarted() {
        assertFalse(isForegroundLifecycleEventFresh(9_999L, 10_000L))
        assertTrue(isForegroundLifecycleEventFresh(10_000L, 10_000L))
        assertTrue(isForegroundLifecycleEventFresh(10_001L, 10_000L))
    }

    @Test
    fun recoveryWaitRequiresFreshLifecycleEventAndVisibleActivity() {
        assertFalse(shouldResolveForegroundRecoveryWait(false, true))
        assertFalse(shouldResolveForegroundRecoveryWait(true, false))
        assertTrue(shouldResolveForegroundRecoveryWait(true, true))
    }

}
