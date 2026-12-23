package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build

/**
 * Assigns stable per-batch occurrence ordinals to UsageEvents identities.
 *
 * UsageEvents does not expose a unique event ID. Multiple Activity instances can
 * therefore produce events with identical timestamps and metadata. The ordinal
 * preserves their multiplicity while making an overlapping query reproduce the
 * same keys when the provider returns the same ordered event batch.
 */
internal fun buildUsageEventDeduplicationKeys(eventBaseKeys: List<String>): List<String> {
    val occurrences = HashMap<String, Int>()
    return eventBaseKeys.map { baseKey ->
        val occurrence = occurrences[baseKey] ?: 0
        occurrences[baseKey] = occurrence + 1
        "$baseKey:$occurrence"
    }
}

/** Removes only identities that can no longer appear in the next overlap query. */
internal fun pruneUsageEventDeduplicationKeys(
    processedKeys: MutableSet<String>,
    earliestRetainedTimestamp: Long
) {
    processedKeys.removeAll { key ->
        val timestamp = key.substringBefore(':').toLongOrNull()
        timestamp == null || timestamp < earliestRetainedTimestamp
    }
}

/** Maps the public UsageEvents lifecycle constants across Android API generations. */
internal fun isUsageActivityResumedEvent(eventType: Int, sdkInt: Int): Boolean =
    if (sdkInt >= Build.VERSION_CODES.Q) {
        eventType == UsageEvents.Event.ACTIVITY_RESUMED
    } else {
        eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
    }

internal fun isUsageActivityPausedEvent(eventType: Int, sdkInt: Int): Boolean =
    if (sdkInt >= Build.VERSION_CODES.Q) {
        eventType == UsageEvents.Event.ACTIVITY_PAUSED
    } else {
        eventType == UsageEvents.Event.MOVE_TO_BACKGROUND
    }

internal fun isUsageActivityStoppedEvent(eventType: Int, sdkInt: Int): Boolean =
    sdkInt >= Build.VERSION_CODES.Q && eventType == UsageEvents.Event.ACTIVITY_STOPPED


/** Returns true when a wall-clock rollback would make the next overlap query invalid. */
internal fun hasUsageEventQueryClockRollback(
    lastQueryAt: Long,
    now: Long,
    overlapMs: Long
): Boolean = lastQueryAt > 0L && now < lastQueryAt - overlapMs

/** Keeps the incremental UsageEvents query anchor monotonic across small wall-clock rollbacks. */
internal fun advanceUsageEventQueryAnchor(lastQueryAt: Long, now: Long): Long =
    maxOf(lastQueryAt, now)


/** Mutable Activity state rebuilt from ordered UsageEvents lifecycle records. */
internal class UsageActivityState {
    val resumedCounts = LinkedHashMap<String, Int>()
    // Android 10+ PAUSED loses focus but can remain visible until STOPPED.
    val pausedVisibleCounts = HashMap<String, Int>()
    val visibleActivityKeys: Set<String>
        get() = LinkedHashSet<String>().apply {
            resumedCounts.forEach { (key, count) -> if (count > 0) add(key) }
            pausedVisibleCounts.forEach { (key, count) -> if (count > 0) add(key) }
        }
    val latestActivityKey: String? get() = resumedCounts.keys.lastOrNull()

    fun clear() {
        resumedCounts.clear()
        pausedVisibleCounts.clear()
    }
}

/** Applies one lifecycle event in place for startup replay and incremental polling. */
internal fun reduceUsageActivityState(
    current: UsageActivityState,
    eventType: Int,
    packageName: String,
    className: String?,
    sdkInt: Int
) {
    val resumed = current.resumedCounts
    val pausedVisible = current.pausedVisibleCounts
    val activityKey = packageName + "\u0000" + (className ?: "<unknown-activity>")
    if (sdkInt >= Build.VERSION_CODES.Q &&
        (eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
            eventType == UsageEvents.Event.DEVICE_STARTUP)
    ) {
        current.clear()
        return
    }

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
            if (sdkInt < Build.VERSION_CODES.Q) {
                // Before Android 10, MOVE_TO_FOREGROUND represents the single
                // resumed foreground Activity. A later event supersedes stale
                // counts when an OEM omits the matching MOVE_TO_BACKGROUND.
                resumed.clear()
            } else {
                // A same-class Activity that resumes again is no longer paused.
                // UsageEvents exposes no instance ID, so prefer consuming one
                // paused occurrence rather than accumulating stale visibility
                // across repeated split-screen focus changes.
                val pausedRemaining = (pausedVisible[activityKey] ?: 0) - 1
                if (pausedRemaining > 0) pausedVisible[activityKey] = pausedRemaining
                else pausedVisible.remove(activityKey)
            }
            // Reinsert so the latest key follows the most recent resume event.
            val resumedCount = (resumed.remove(activityKey) ?: 0) + 1
            resumed[activityKey] = resumedCount
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            val remaining = (resumed[activityKey] ?: 0) - 1
            if (remaining > 0) resumed[activityKey] = remaining
            else resumed.remove(activityKey)

            if (sdkInt >= Build.VERSION_CODES.Q) {
                // PAUSED may be the first event in the bounded replay window.
                pausedVisible[activityKey] = (pausedVisible[activityKey] ?: 0) + 1
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            if (className == null) {
                val packagePrefix = "$packageName\u0000"
                pausedVisible.keys.removeAll { it.startsWith(packagePrefix) }
            } else {
                // Without an Activity instance ID, STOPPED cannot be matched to
                // a specific same-class instance. Consume only one paused instance;
                // never clear other instances or a still-resumed count.
                val pausedRemaining = (pausedVisible[activityKey] ?: 0) - 1
                if (pausedRemaining > 0) pausedVisible[activityKey] = pausedRemaining
                else pausedVisible.remove(activityKey)
            }
        }
    }
}

/**
 * The business layer has three meaningful selected-app states:
 * 0 = not visible, 1 = latest resumed app, fake-1 = visible but another app
 * resumed more recently (for example a split-screen or floating window).
 * Null is reserved for a snapshot with no reconstructed visible Activity.
 */
internal enum class SelectedAppForegroundState {
    NOT_VISIBLE,
    FOREGROUND,
    VISIBLE_NOT_FOREGROUND,
    UNKNOWN
}

internal fun resolveSelectedAppForegroundState(
    visibleActivityKeys: Set<String>,
    latestResumedActivityKey: String?,
    selectedPackages: Set<String>
): SelectedAppForegroundState {
    if (visibleActivityKeys.isEmpty()) return SelectedAppForegroundState.UNKNOWN

    val selectedVisible = visibleActivityKeys.any {
        it.substringBefore('\u0000') in selectedPackages
    }
    if (!selectedVisible) return SelectedAppForegroundState.NOT_VISIBLE

    val latestResumedIsSelected = latestResumedActivityKey != null &&
        latestResumedActivityKey in visibleActivityKeys &&
        latestResumedActivityKey.substringBefore('\u0000') in selectedPackages

    return if (latestResumedIsSelected) {
        SelectedAppForegroundState.FOREGROUND
    } else {
        SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND
    }
}

/** Converts the three business states to the existing protection gate. */
internal fun SelectedAppForegroundState.isSelectedAppActive(): Boolean? = when (this) {
    SelectedAppForegroundState.NOT_VISIBLE -> false
    SelectedAppForegroundState.FOREGROUND,
    SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND -> true
    SelectedAppForegroundState.UNKNOWN -> null
}

/** Compatibility helper for callers that only need visible/not-visible. */
internal fun isSelectedAppVisible(
    visibleActivityKeys: Set<String>,
    selectedPackages: Set<String>
): Boolean? {
    if (visibleActivityKeys.isEmpty()) return null
    return visibleActivityKeys.any { it.substringBefore('\u0000') in selectedPackages }
}


/** Query failures never prove that the selected app was left. */
internal fun foregroundQueryFailureNotice(
    outcome: UsageEventsQueryExecutor.Outcome<*>
): ProtectionNotice.ForegroundStateUnknown? = when (outcome) {
    is UsageEventsQueryExecutor.Outcome.Success -> null
    UsageEventsQueryExecutor.Outcome.TimedOut,
    UsageEventsQueryExecutor.Outcome.Busy,
    is UsageEventsQueryExecutor.Outcome.Failed,
    UsageEventsQueryExecutor.Outcome.Closed ->
        ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS)
}
