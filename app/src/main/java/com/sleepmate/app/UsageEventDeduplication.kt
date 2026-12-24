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
    val pausedVisibleCounts = HashMap<String, Int>()
    val visibleActivityKeys = LinkedHashSet<String>()
    // UsageEvents exposes no Activity instance ID; timestamps reject older records per class key.
    val latestLifecycleEventTimestamps = HashMap<String, Long>()
    val latestActivityKey: String? get() = resumedCounts.keys.lastOrNull()

    fun clear() {
        resumedCounts.clear()
        pausedVisibleCounts.clear()
        visibleActivityKeys.clear()
        latestLifecycleEventTimestamps.clear()
    }
}

/** Applies one lifecycle event; an older record cannot overwrite newer state for the same class. */
internal fun reduceUsageActivityState(
    current: UsageActivityState,
    eventType: Int,
    packageName: String,
    className: String?,
    sdkInt: Int,
    timestamp: Long = 0L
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

    if (timestamp > 0L) {
        if (className == null && isUsageActivityStoppedEvent(eventType, sdkInt)) {
            val prefix = "$packageName\u0000"
            current.latestLifecycleEventTimestamps.keys.filter { it.startsWith(prefix) }.forEach { key ->
                if (timestamp < (current.latestLifecycleEventTimestamps[key] ?: 0L)) return@forEach
                current.latestLifecycleEventTimestamps[key] = timestamp
                current.visibleActivityKeys.remove(key)
                resumed.remove(key)
                pausedVisible.remove(key)
            }
            return
        }
        if (timestamp < (current.latestLifecycleEventTimestamps[activityKey] ?: 0L)) return
        current.latestLifecycleEventTimestamps[activityKey] = timestamp
    }

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
            val count = (resumed.remove(activityKey) ?: 0) + 1
            resumed[activityKey] = count
            current.visibleActivityKeys.add(activityKey)
        }
        isUsageActivityPausedEvent(eventType, sdkInt) -> {
            val remaining = (resumed[activityKey] ?: 0) - 1
            if (remaining > 0) resumed[activityKey] = remaining else resumed.remove(activityKey)
            if (sdkInt >= Build.VERSION_CODES.Q) {
                pausedVisible[activityKey] = (pausedVisible[activityKey] ?: 0) + 1
                current.visibleActivityKeys.add(activityKey)
            } else {
                current.visibleActivityKeys.remove(activityKey)
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            if (className == null) {
                val prefix = "$packageName\u0000"
                current.visibleActivityKeys.removeAll { it.startsWith(prefix) }
                resumed.keys.removeAll { it.startsWith(prefix) }
                pausedVisible.keys.removeAll { it.startsWith(prefix) }
            } else {
                val resumedCount = resumed[activityKey] ?: 0
                if (resumedCount == 0) {
                    pausedVisible.remove(activityKey)
                } else {
                    val pausedRemaining = (pausedVisible[activityKey] ?: 0) - 1
                    if (pausedRemaining > 0) pausedVisible[activityKey] = pausedRemaining
                    else if (pausedRemaining == 0) pausedVisible.remove(activityKey)
                    else {
                        val resumedRemaining = resumedCount - 1
                        if (resumedRemaining > 0) resumed[activityKey] = resumedRemaining else resumed.remove(activityKey)
                    }
                }
                if ((pausedVisible[activityKey] ?: 0) + (resumed[activityKey] ?: 0) > 0) current.visibleActivityKeys.add(activityKey)
                else current.visibleActivityKeys.remove(activityKey)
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
