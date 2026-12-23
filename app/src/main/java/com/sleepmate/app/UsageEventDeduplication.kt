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
    val visibleActivityKeys = LinkedHashSet<String>()
    val latestActivityKey: String? get() = resumedCounts.keys.lastOrNull()

    fun clear() {
        resumedCounts.clear()
        pausedVisibleCounts.clear()
        visibleActivityKeys.clear()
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
                current.visibleActivityKeys.clear()
            }
            // Reinsert so the latest key follows the most recent resume event.
            val resumedCount = (resumed.remove(activityKey) ?: 0) + 1
            resumed[activityKey] = resumedCount
            current.visibleActivityKeys.add(activityKey)
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            val remaining = (resumed[activityKey] ?: 0) - 1
            if (remaining > 0) resumed[activityKey] = remaining
            else resumed.remove(activityKey)

            if (sdkInt >= Build.VERSION_CODES.Q) {
                // PAUSED may be the first event in the bounded replay window.
                pausedVisible[activityKey] = (pausedVisible[activityKey] ?: 0) + 1
                current.visibleActivityKeys.add(activityKey)
            } else {
                current.visibleActivityKeys.remove(activityKey)
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            if (className == null) {
                val packagePrefix = "$packageName\u0000"
                pausedVisible.keys.removeAll { it.startsWith(packagePrefix) }
                current.visibleActivityKeys.removeAll {
                    it.startsWith(packagePrefix) && it !in resumed.keys
                }
            } else {
                val pausedCount = pausedVisible[activityKey] ?: 0
                val resumedCount = resumed[activityKey] ?: 0
                if (pausedCount > 0 && resumedCount > 0) {
                    // Close the paused instance first, preserving a newer
                    // same-class RESUMED instance.
                    if (pausedCount > 1) pausedVisible[activityKey] = pausedCount - 1
                    else pausedVisible.remove(activityKey)
                } else if (pausedCount > 0) {
                    // With no remaining RESUMED instance, STOPPED closes the
                    // stale paused evidence for this Activity class.
                    pausedVisible.remove(activityKey)
                } else {
                    // Some device/window transitions deliver STOPPED without
                    // PAUSED. Close one unmatched RESUMED instance rather than
                    // retaining a permanently visible phantom Activity.
                    if (resumedCount > 1) resumed[activityKey] = resumedCount - 1
                    else resumed.remove(activityKey)
                }

                if ((pausedVisible[activityKey] ?: 0) + (resumed[activityKey] ?: 0) > 0) {
                    current.visibleActivityKeys.add(activityKey)
                } else {
                    current.visibleActivityKeys.remove(activityKey)
                }
            }
        }
    }
}

/**
 * UsageEvents does not expose top-resumed focus. If selected and non-selected
 * packages both remain RESUMED, event order cannot establish which group owns
 * focus. Multiple packages within only one group are still unambiguous.
 */
internal enum class SelectedForegroundState {
    SELECTED_APP,
    OTHER_APP,
    NO_RESUMED_ACTIVITY,
    AMBIGUOUS
}

internal fun resolveSelectedForegroundState(
    resumedCounts: Map<String, Int>,
    selectedPackages: Set<String>
): SelectedForegroundState {
    val resumedPackages = resumedCounts.entries
        .filter { it.value > 0 }
        .map { it.key.substringBefore('\u0000') }
        .toSet()
    if (resumedPackages.isEmpty()) return SelectedForegroundState.NO_RESUMED_ACTIVITY
    val hasSelectedPackage = resumedPackages.any { it in selectedPackages }
    val hasOtherPackage = resumedPackages.any { it !in selectedPackages }
    return when {
        hasSelectedPackage && hasOtherPackage -> SelectedForegroundState.AMBIGUOUS
        hasSelectedPackage -> SelectedForegroundState.SELECTED_APP
        else -> SelectedForegroundState.OTHER_APP
    }
}

/** A foreground decision that is safe to use for protection and notification transitions. */
internal enum class ForegroundMonitorDecision {
    SELECTED_APP,
    OTHER_APP,
    UNKNOWN
}

internal fun resolveForegroundMonitorDecision(
    state: SelectedForegroundState
): ForegroundMonitorDecision = when (state) {
    SelectedForegroundState.SELECTED_APP -> ForegroundMonitorDecision.SELECTED_APP
    SelectedForegroundState.OTHER_APP -> ForegroundMonitorDecision.OTHER_APP
    SelectedForegroundState.NO_RESUMED_ACTIVITY,
    SelectedForegroundState.AMBIGUOUS -> ForegroundMonitorDecision.UNKNOWN
}

/** Avoids repeating a foreground transition when the published state is already current. */
internal fun shouldApplyTargetForegroundTransition(
    foregroundStateKnown: Boolean,
    currentTargetAppForeground: Boolean,
    nextTargetAppForeground: Boolean
): Boolean = !foregroundStateKnown || currentTargetAppForeground != nextTargetAppForeground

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
