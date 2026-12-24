package com.sleepmate.app

/** A lifecycle event is fresh only when it occurred after recovery began. */
internal fun isForegroundLifecycleEventFresh(
    eventTimestamp: Long,
    waitingStartedAtWallTimeMs: Long
): Boolean = waitingStartedAtWallTimeMs > 0L && eventTimestamp >= waitingStartedAtWallTimeMs

/** A visible selected app is immediately usable; otherwise wait for a fresh lifecycle event. */
internal fun shouldResolveForegroundRecoveryWait(
    selectedAppVisible: Boolean?,
    observedFreshLifecycleEvent: Boolean,
    hasVisibleActivity: Boolean
): Boolean = selectedAppVisible == true ||
    (observedFreshLifecycleEvent && hasVisibleActivity)
