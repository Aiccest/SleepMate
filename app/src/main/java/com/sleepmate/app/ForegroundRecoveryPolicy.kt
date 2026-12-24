package com.sleepmate.app

/** A lifecycle event is fresh only when it occurred after recovery began. */
internal fun isForegroundLifecycleEventFresh(
    eventTimestamp: Long,
    waitingStartedAtWallTimeMs: Long
): Boolean = waitingStartedAtWallTimeMs > 0L && eventTimestamp >= waitingStartedAtWallTimeMs

/**
 * Any non-empty reconstructed visibility snapshot resolves recovery:
 * selected visibility means active; only other apps visible means inactive.
 * An empty snapshot stays unknown until a fresh event produces visible state.
 */
internal fun shouldResolveForegroundRecoveryWait(
    selectedAppVisible: Boolean?,
    observedFreshLifecycleEvent: Boolean,
    hasVisibleActivity: Boolean
): Boolean = selectedAppVisible != null ||
    (observedFreshLifecycleEvent && hasVisibleActivity)
