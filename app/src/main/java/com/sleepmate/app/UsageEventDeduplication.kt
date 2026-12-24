package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build

/** Builds the public UsageEvents identity without conflating null and empty class names. */
internal fun usageEventDeduplicationBaseKey(
    timestamp: Long,
    eventType: Int,
    packageName: String,
    className: String?
): String = "$timestamp:$eventType:$packageName:\${className ?: "<null>"}"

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
    // One entry per Activity class. Repeated lifecycle events update state, never accumulate counts.
    val resumedActivityKeys = LinkedHashSet<String>()
    val pausedVisibleActivityKeys = LinkedHashSet<String>()
    val latestLifecycleEventAtMsByActivityKey = HashMap<String, Long>()
    val visibleActivityKeys: Set<String>
        get() = LinkedHashSet<String>().apply {
            addAll(resumedActivityKeys)
            addAll(pausedVisibleActivityKeys)
        }
    // Read-only compatibility views for existing diagnostics and recovery summaries.
    val resumedCounts: Map<String, Int> get() = resumedActivityKeys.associateWith { 1 }
    val pausedVisibleCounts: Map<String, Int> get() = pausedVisibleActivityKeys.associateWith { 1 }
    val latestActivityKey: String? get() = resumedActivityKeys.lastOrNull()

    fun clear() {
        resumedActivityKeys.clear()
        pausedVisibleActivityKeys.clear()
        latestLifecycleEventAtMsByActivityKey.clear()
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
            val latestEventAt = current.latestLifecycleEventAtMsByActivityKey[activityKey]
            if (latestEventAt == null || eventTimestampMs == null || eventTimestampMs >= latestEventAt) {
                if (sdkInt < Build.VERSION_CODES.Q) {
                    resumed.clear()
                    pausedVisible.clear()
                    current.latestLifecycleEventAtMsByActivityKey.clear()
                } else {
                    pausedVisible.remove(activityKey)
                }
                resumed.remove(activityKey)
                resumed.add(activityKey)
                if (eventTimestampMs != null) {
                    current.latestLifecycleEventAtMsByActivityKey[activityKey] = eventTimestampMs
                } else {
                    current.latestLifecycleEventAtMsByActivityKey.remove(activityKey)
                }
            }
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            val latestEventAt = current.latestLifecycleEventAtMsByActivityKey[activityKey]
            if (latestEventAt == null || eventTimestampMs == null || eventTimestampMs >= latestEventAt) {
                resumed.remove(activityKey)
                if (sdkInt >= Build.VERSION_CODES.Q) pausedVisible.add(activityKey)
                if (eventTimestampMs != null) {
                    current.latestLifecycleEventAtMsByActivityKey[activityKey] = eventTimestampMs
                } else {
                    current.latestLifecycleEventAtMsByActivityKey.remove(activityKey)
                }
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            if (className == null) {
                val prefix = "$packageName\u0000"
                resumed.removeAll { it.startsWith(prefix) }
                pausedVisible.removeAll { it.startsWith(prefix) }
                current.latestLifecycleEventAtMsByActivityKey.keys
                    .filter { it.startsWith(prefix) }
                    .forEach { key ->
                        if (eventTimestampMs != null) {
                            current.latestLifecycleEventAtMsByActivityKey[key] = eventTimestampMs
                        } else {
                            current.latestLifecycleEventAtMsByActivityKey.remove(key)
                        }
                    }
            } else {
                val latestEventAt = current.latestLifecycleEventAtMsByActivityKey[activityKey]
                if (latestEventAt == null || eventTimestampMs == null || eventTimestampMs >= latestEventAt) {
                    pausedVisible.remove(activityKey)
                    resumed.remove(activityKey)
                    if (eventTimestampMs != null) {
                        current.latestLifecycleEventAtMsByActivityKey[activityKey] = eventTimestampMs
                    } else {
                        current.latestLifecycleEventAtMsByActivityKey.remove(activityKey)
                    }
                }
            }
        }
    }
}

/**
 * A paused selected Activity can remain visible behind another split-screen app.
 * Legacy releases continue using the latest-RESUMED package.
 */
internal fun isSelectedAppActiveForSdk(
    sdkInt: Int,
    latestResumedPackage: String?,
    selectedPackages: Set<String>,
    visibleActivityKeys: Set<String>
): Boolean = if (sdkInt >= Build.VERSION_CODES.Q) {
    visibleActivityKeys.any { it.substringBefore('\u0000') in selectedPackages }
} else {
    latestResumedPackage != null && latestResumedPackage in selectedPackages
}

/** A selected app remains active while any of its Activity classes are visible. */
internal fun isSelectedAppVisible(
    visibleActivityKeys: Set<String>,
    selectedPackages: Set<String>
): Boolean? {
    if (visibleActivityKeys.isEmpty()) return null
    return visibleActivityKeys.any { it.substringBefore('\u0000') in selectedPackages }
}

/** Query failures are unknown, never evidence that the selected app was left. */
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
