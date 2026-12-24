package com.sleepmate.app

/** A lifecycle event is fresh only when it occurred after recovery began. */
internal fun isForegroundLifecycleEventFresh(
    eventTimestamp: Long,
    waitingStartedAtWallTimeMs: Long
): Boolean = waitingStartedAtWallTimeMs > 0L && eventTimestamp >= waitingStartedAtWallTimeMs

/**
 * A recovered selected app is immediately usable when it is visible.
 * Otherwise, a fresh lifecycle event plus any visible Activity establishes
 * the current foreground state.
 */
internal fun shouldResolveForegroundRecoveryWait(
    selectedAppVisible: Boolean?,
    observedFreshLifecycleEvent: Boolean,
    hasVisibleActivity: Boolean
): Boolean = selectedAppVisible != null ||
    (observedFreshLifecycleEvent && hasVisibleActivity)
