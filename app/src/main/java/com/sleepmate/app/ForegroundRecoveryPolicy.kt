package com.sleepmate.app

/**
 * A pre-recreation non-target RESUMED record is not proof that the user left
 * the selected app when it is materially older than this service instance.
 *
 * A very recent transition immediately before onCreate is still useful
 * evidence: the service can be created just after Android records the
 * foreground transition. Keep this grace period narrow so older history
 * remains unresolved until a post-recovery RESUMED event arrives.
 */
internal const val RECOVERED_FOREGROUND_PRE_CREATION_GRACE_MS = 1_000L

internal fun shouldDeferRecoveredNonTargetForeground(
    isServiceRecovery: Boolean,
    selectedAppVisible: Boolean,
    latestResumedEventTimestamp: Long,
    serviceCreatedAtWallTimeMs: Long
): Boolean =
    isServiceRecovery &&
        !selectedAppVisible &&
        latestResumedEventTimestamp < serviceCreatedAtWallTimeMs -
            RECOVERED_FOREGROUND_PRE_CREATION_GRACE_MS


/** A lifecycle record is fresh only when it occurred after the current unresolved wait began. */
internal fun isForegroundLifecycleEventFresh(
    eventTimestamp: Long,
    waitingStartedAtWallTimeMs: Long
): Boolean = waitingStartedAtWallTimeMs > 0L && eventTimestamp >= waitingStartedAtWallTimeMs

/** A fresh lifecycle record resolves recovery when at least one Activity remains visible. */
internal fun shouldResolveForegroundRecoveryWait(
    observedFreshLifecycleEvent: Boolean,
    hasVisibleActivity: Boolean
): Boolean = observedFreshLifecycleEvent && hasVisibleActivity
