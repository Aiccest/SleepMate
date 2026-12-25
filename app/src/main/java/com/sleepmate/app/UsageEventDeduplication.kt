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
    // UsageEvents has no Activity-instance ID; order lifecycle events by package/class.
    val lastLifecycleTimestampByActivity = HashMap<String, Long>()
    // Legacy MOVE_TO_FOREGROUND/BACKGROUND is one package foreground timeline.
    var lastLegacyLifecycleTimestamp: Long? = null
    // Also rejects delayed RESUMED events for classes not seen before package STOPPED.
    val lastPackageStoppedTimestamp = HashMap<String, Long>()
    val latestActivityKey: String? get() = resumedCounts.keys.lastOrNull()

    fun clear() {
        resumedCounts.clear()
        pausedVisibleCounts.clear()
        visibleActivityKeys.clear()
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
    val resumed = current.resumedCounts
    val pausedVisible = current.pausedVisibleCounts
    val activityKey = packageName + "\u0000" + (className ?: "<unknown-activity>")

    // Android 10+ lifecycle records are ordered independently per Activity key.
    // Pre-Android 10 foreground/background records retain their own global timeline.
    if (eventTimestampMs != null &&
        sdkInt < Build.VERSION_CODES.Q &&
        (isUsageActivityResumedEvent(eventType, sdkInt) ||
            isUsageActivityPausedEvent(eventType, sdkInt))
    ) {
        val previous = current.lastLegacyLifecycleTimestamp
        if (previous != null && eventTimestampMs < previous) return
        current.lastLegacyLifecycleTimestamp = maxOf(previous ?: Long.MIN_VALUE, eventTimestampMs)
    }

    if (eventTimestampMs != null && isUsageActivityStoppedEvent(eventType, sdkInt) && className == null) {
        val previousStop = current.lastPackageStoppedTimestamp[packageName]
        if (previousStop != null && eventTimestampMs < previousStop) return
        current.lastPackageStoppedTimestamp[packageName] = maxOf(previousStop ?: Long.MIN_VALUE, eventTimestampMs)
        val packagePrefix = "$packageName\\u0000"
        val affectedKeys = current.lastLifecycleTimestampByActivity
            .filter { (key, timestamp) -> key.startsWith(packagePrefix) && timestamp <= eventTimestampMs }
            .keys.toList()
        affectedKeys.forEach { key ->
            resumed.remove(key)
            pausedVisible.remove(key)
            current.visibleActivityKeys.remove(key)
            current.lastLifecycleTimestampByActivity[key] = eventTimestampMs
        }
        return
    }

    if (eventTimestampMs != null) {
        val packageStoppedAt = current.lastPackageStoppedTimestamp[packageName]
        if (packageStoppedAt != null && eventTimestampMs < packageStoppedAt) return
        val previous = current.lastLifecycleTimestampByActivity[activityKey]
        if (previous != null && eventTimestampMs < previous) return
    }

    if (sdkInt >= Build.VERSION_CODES.Q &&
        (eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
            eventType == UsageEvents.Event.DEVICE_STARTUP)
    ) {
        current.clear()
        return
    }

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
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
                // STOPPED must never consume a RESUMED count: without an
                // Activity instance ID it may belong to an older same-class instance.
                // If no instance remains resumed, clear repeated PAUSED records for
                // this class so an OEM duplicate cannot leave a phantom visible page.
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
    }

    if (eventTimestampMs != null &&
        (isUsageActivityResumedEvent(eventType, sdkInt) ||
            isUsageActivityPausedEvent(eventType, sdkInt) ||
            isUsageActivityStoppedEvent(eventType, sdkInt))
    ) {
        val previous = current.lastLifecycleTimestampByActivity[activityKey]
        if (previous == null || eventTimestampMs > previous) {
            current.lastLifecycleTimestampByActivity[activityKey] = eventTimestampMs
        }
    }
}

/**
 * UsageEvents cannot expose another app's top-resumed callback. The latest
 * currently-resumed package is the best available foreground signal; a merely
 * visible PAUSED split-screen Activity must not keep protection active.
 */
internal fun isSelectedAppActive(
    latestResumedPackage: String?,
    selectedPackages: Set<String>
): Boolean = latestResumedPackage != null && latestResumedPackage in selectedPackages
