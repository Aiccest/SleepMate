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
 * preserves event multiplicity for overlap deduplication. Visibility state itself
 * is aggregated by package/class because instance-level identity is unavailable.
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
    val resumedActivityKeys = LinkedHashSet<String>()
    val pausedVisibleActivityKeys = LinkedHashSet<String>()

    // Retain the last lifecycle time per package/class key, even after it becomes invisible.
    // UsageEvents has no public Activity-instance ID, so same-class instances share this key.
    internal val lastLifecycleTimestampByActivity = HashMap<String, Long>()

    // Legacy MOVE_TO_FOREGROUND/BACKGROUND describes one foreground timeline,
    // unlike Android 10+ Activity-scoped lifecycle events.
    internal var lastLegacyLifecycleTimestamp: Long? = null
    internal val lastPackageStoppedTimestamp = HashMap<String, Long>()

    val visibleActivityKeys: Set<String>
        get() = LinkedHashSet<String>().apply {
            addAll(resumedActivityKeys)
            addAll(pausedVisibleActivityKeys)
        }

    // Derive the latest key only from Activities that are still RESUMED.
    val latestActivityKey: String?
        get() = resumedActivityKeys.withIndex().maxWithOrNull(
            compareBy<IndexedValue<String>> {
                lastLifecycleTimestampByActivity[it.value] ?: Long.MIN_VALUE
            }.thenBy { it.index }
        )?.value

    fun clear() {
        resumedActivityKeys.clear()
        pausedVisibleActivityKeys.clear()
        lastLifecycleTimestampByActivity.clear()
        lastLegacyLifecycleTimestamp = null
        lastPackageStoppedTimestamp.clear()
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
) {
    val resumed = current.resumedActivityKeys
    val pausedVisible = current.pausedVisibleActivityKeys

    // Legacy events describe one foreground timeline. Keep their ordering
    // separate from the per-Activity timestamps used by Android 10+.
    if (sdkInt < Build.VERSION_CODES.Q &&
        (isUsageActivityResumedEvent(eventType, sdkInt) ||
            isUsageActivityPausedEvent(eventType, sdkInt)) &&
        eventTimestampMs != null
    ) {
        val previousLegacyTimestamp = current.lastLegacyLifecycleTimestamp
        if (previousLegacyTimestamp != null && eventTimestampMs < previousLegacyTimestamp) {
            return
        }
        current.lastLegacyLifecycleTimestamp = maxOf(
            previousLegacyTimestamp ?: Long.MIN_VALUE,
            eventTimestampMs
        )
    }

    if (sdkInt >= Build.VERSION_CODES.Q &&
        (eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
            eventType == UsageEvents.Event.DEVICE_STARTUP)
    ) {
        current.clear()
        return
    }

    if (isUsageActivityStoppedEvent(eventType, sdkInt) && className == null) {
        if (eventTimestampMs != null) {
            val previousPackageStop = current.lastPackageStoppedTimestamp[packageName]
            if (previousPackageStop != null && eventTimestampMs < previousPackageStop) return
            current.lastPackageStoppedTimestamp[packageName] = maxOf(
                previousPackageStop ?: Long.MIN_VALUE,
                eventTimestampMs
            )
        }
        val packagePrefix = "$packageName\u0000"
        val affectedKeys = if (eventTimestampMs == null) {
            (resumed + pausedVisible).filter { it.startsWith(packagePrefix) }.toSet()
        } else {
            current.lastLifecycleTimestampByActivity
                .filter { (key, lastTimestamp) ->
                    key.startsWith(packagePrefix) && lastTimestamp <= eventTimestampMs
                }
                .keys
        }
        affectedKeys.forEach { key ->
            resumed.remove(key)
            pausedVisible.remove(key)
            if (eventTimestampMs != null) {
                // Keep the package STOPPED time to reject older events for any class in this package.
                current.lastLifecycleTimestampByActivity[key] = eventTimestampMs
            }
        }
        return
    }

    val packageStoppedAt = current.lastPackageStoppedTimestamp[packageName]
    if (eventTimestampMs != null && packageStoppedAt != null &&
        eventTimestampMs < packageStoppedAt
    ) return

    val activityKey = packageName + "\u0000" + (className ?: "<unknown-activity>")
    val previousTimestamp = current.lastLifecycleTimestampByActivity[activityKey]
    if (eventTimestampMs != null &&
        previousTimestamp != null &&
        eventTimestampMs < previousTimestamp
    ) return

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
            if (sdkInt < Build.VERSION_CODES.Q) {
                // Legacy foreground events identify the single current foreground Activity.
                resumed.clear()
                pausedVisible.clear()
            } else {
                pausedVisible.remove(activityKey)
            }
            // Reinsert so equal-timestamp RESUMED events retain their actual event order.
            resumed.remove(activityKey)
            resumed.add(activityKey)
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            resumed.remove(activityKey)
            if (sdkInt >= Build.VERSION_CODES.Q) {
                pausedVisible.add(activityKey)
            } else {
                pausedVisible.remove(activityKey)
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            pausedVisible.remove(activityKey)
            resumed.remove(activityKey)
        }
    }

    if (eventTimestampMs != null &&
        (previousTimestamp == null || eventTimestampMs > previousTimestamp)
    ) {
        current.lastLifecycleTimestampByActivity[activityKey] = eventTimestampMs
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
