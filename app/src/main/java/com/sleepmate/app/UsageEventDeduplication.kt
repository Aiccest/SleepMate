package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build

/** Builds the exact public UsageEvents identity: timestamp plus event/package/activity key. */
internal fun usageEventDeduplicationBaseKey(
    timestamp: Long,
    eventType: Int,
    packageName: String,
    className: String?
): String = "$timestamp:$eventType:$packageName:${className ?: "<null>"}"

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


/** Activity visibility reconstructed from ordered UsageEvents lifecycle records. */
internal class UsageActivityState {
    val resumedCounts = LinkedHashMap<String, Int>()
    // PAUSED Activities remain visible until STOPPED; counts model same-class instances.
    val pausedVisibleCounts = HashMap<String, Int>()
    val visibleActivityKeys = LinkedHashSet<String>()
    // Compatibility views for callers/tests that only need key membership.
    val resumedActivityKeys: Set<String> get() = resumedCounts.keys
    val pausedVisibleActivityKeys: Set<String>
        get() = pausedVisibleCounts.filterValues { it > 0 }.keys
    // UsageEvents has no Activity-instance ID; order lifecycle events by package/class.
    val lastLifecycleTimestampByActivity = HashMap<String, Long>()
    // Package-level STOPPED can precede a delayed event for a class not yet seen.
    val lastStoppedTimestampByPackage = HashMap<String, Long>()
    // Legacy MOVE_TO_FOREGROUND/BACKGROUND is one package foreground timeline.
    var lastLegacyLifecycleTimestamp: Long? = null
    // Select the newest still-resumed Activity by event time, not query arrival order.
    val latestActivityKey: String?
        get() = resumedCounts.keys.withIndex().maxWithOrNull(
            compareBy<IndexedValue<String>> {
                lastLifecycleTimestampByActivity[it.value] ?: Long.MIN_VALUE
            }.thenBy { it.index }
        )?.value

    fun clear() {
        resumedCounts.clear()
        pausedVisibleCounts.clear()
        visibleActivityKeys.clear()
        lastLifecycleTimestampByActivity.clear()
        lastStoppedTimestampByPackage.clear()
        lastLegacyLifecycleTimestamp = null
    }
}

/** Applies one lifecycle event in place for startup replay and incremental polling. */
internal fun reduceUsageActivityState(
    current: UsageActivityState,
    eventType: Int,
    packageName: String,
    className: String?,
    sdkInt: Int,
    eventTimestampMs: Long? = null
): Boolean {
    val resumed = current.resumedCounts
    val pausedVisible = current.pausedVisibleCounts
    val activityKey = packageName + "\u0000" + (className ?: "<unknown-activity>")

    // Legacy events describe one foreground timeline, not independent Activity instances.
    if (eventTimestampMs != null &&
        sdkInt < Build.VERSION_CODES.Q &&
        (isUsageActivityResumedEvent(eventType, sdkInt) ||
            isUsageActivityPausedEvent(eventType, sdkInt))
    ) {
        val previous = current.lastLegacyLifecycleTimestamp
        if (previous != null && eventTimestampMs < previous) return false
        current.lastLegacyLifecycleTimestamp = maxOf(previous ?: Long.MIN_VALUE, eventTimestampMs)
    }

    if (sdkInt >= Build.VERSION_CODES.Q &&
        (eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
            eventType == UsageEvents.Event.DEVICE_STARTUP)
    ) {
        current.clear()
        return true
    }

    if (isUsageActivityStoppedEvent(eventType, sdkInt) && className == null) {
        if (eventTimestampMs != null) {
            val previousPackageStop = current.lastStoppedTimestampByPackage[packageName]
            if (previousPackageStop != null && eventTimestampMs < previousPackageStop) return false
            current.lastStoppedTimestampByPackage[packageName] =
                maxOf(previousPackageStop ?: Long.MIN_VALUE, eventTimestampMs)
        }
        val packagePrefix = "$packageName\u0000"
        val affectedKeys = (resumed.keys + pausedVisible.keys).filter { key ->
            key.startsWith(packagePrefix) &&
                (eventTimestampMs == null ||
                    (current.lastLifecycleTimestampByActivity[key] ?: Long.MIN_VALUE) <= eventTimestampMs)
        }
        affectedKeys.forEach { key ->
            resumed.remove(key)
            pausedVisible.remove(key)
            current.visibleActivityKeys.remove(key)
            if (eventTimestampMs != null) {
                val previous = current.lastLifecycleTimestampByActivity[key]
                current.lastLifecycleTimestampByActivity[key] =
                    maxOf(previous ?: Long.MIN_VALUE, eventTimestampMs)
            }
        }
        return true
    }

    if (eventTimestampMs != null && sdkInt >= Build.VERSION_CODES.Q && className != null) {
        val packageStoppedAt = current.lastStoppedTimestampByPackage[packageName]
        if (packageStoppedAt != null && eventTimestampMs < packageStoppedAt) return false
        val previous = current.lastLifecycleTimestampByActivity[activityKey]
        if (previous != null && eventTimestampMs < previous) return false
    }

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
            if (sdkInt < Build.VERSION_CODES.Q) {
                // Legacy MOVE_TO_FOREGROUND is one package foreground timeline.
                resumed.clear()
                pausedVisible.clear()
                current.visibleActivityKeys.clear()
                resumed[activityKey] = 1
            } else {
                // Reinsert on every RESUMED so equal-timestamp events retain arrival order.
                resumed[activityKey] = (resumed.remove(activityKey) ?: 0) + 1
            }
            current.visibleActivityKeys.add(activityKey)
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            if (sdkInt < Build.VERSION_CODES.Q) {
                // Close only the package that moved to background; a delayed
                // background event must not erase a newer package's foreground.
                val remaining = (resumed[activityKey] ?: 0) - 1
                if (remaining > 0) resumed[activityKey] = remaining
                else resumed.remove(activityKey)
                pausedVisible.remove(activityKey)
                current.visibleActivityKeys.remove(activityKey)
            } else {
                val remaining = (resumed[activityKey] ?: 0) - 1
                if (remaining > 0) resumed[activityKey] = remaining
                else resumed.remove(activityKey)

                pausedVisible[activityKey] = (pausedVisible[activityKey] ?: 0) + 1
                current.visibleActivityKeys.add(activityKey)
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            // Without an instance ID, STOPPED may belong to an older same-class instance.
            // Never consume RESUMED; clear PAUSED residue only when none remains resumed.
            val resumedCount = resumed[activityKey] ?: 0
            if (resumedCount == 0) {
                pausedVisible.remove(activityKey)
            } else {
                val pausedRemaining = (pausedVisible[activityKey] ?: 0) - 1
                if (pausedRemaining > 0) pausedVisible[activityKey] = pausedRemaining
                else pausedVisible.remove(activityKey)
            }

            if ((pausedVisible[activityKey] ?: 0) + (resumed[activityKey] ?: 0) > 0) {
                current.visibleActivityKeys.add(activityKey)
            } else {
                current.visibleActivityKeys.remove(activityKey)
            }
        }
    }

    if (eventTimestampMs != null && className != null &&
        (isUsageActivityResumedEvent(eventType, sdkInt) ||
            isUsageActivityPausedEvent(eventType, sdkInt) ||
            isUsageActivityStoppedEvent(eventType, sdkInt))
    ) {
        val previous = current.lastLifecycleTimestampByActivity[activityKey]
        if (previous == null || eventTimestampMs > previous) {
            current.lastLifecycleTimestampByActivity[activityKey] = eventTimestampMs
        }
    }
    return true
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
