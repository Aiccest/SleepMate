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
    // One entry per Activity class. Repeated lifecycle events update state,
    // never accumulate occurrence counts.
    val resumedActivityKeys = LinkedHashSet<String>()
    val pausedVisibleActivityKeys = LinkedHashSet<String>()
    val latestLifecycleEventAtMsByActivityKey = HashMap<String, Long>()
    var latestDeviceResetTimestampMs: Long? = null
    var latestAppliedEventTimestampMs: Long? = null
    val visibleActivityKeys: Set<String>
        get() = LinkedHashSet<String>().apply {
            addAll(resumedActivityKeys)
            addAll(pausedVisibleActivityKeys)
        }
    // Preserve insertion order for equal/unknown timestamps, but use event time
    // when batches contain records delivered out of chronological order.
    val latestActivityKey: String?
        get() {
            var latestKey: String? = null
            var latestTimestamp = Long.MIN_VALUE
            resumedActivityKeys.forEach { key ->
                val timestamp = latestLifecycleEventAtMsByActivityKey[key] ?: Long.MIN_VALUE
                if (latestKey == null || timestamp >= latestTimestamp) {
                    latestKey = key
                    latestTimestamp = timestamp
                }
            }
            return latestKey
        }

    fun clear() {
        resumedActivityKeys.clear()
        pausedVisibleActivityKeys.clear()
        latestLifecycleEventAtMsByActivityKey.clear()
        latestDeviceResetTimestampMs = null
        latestAppliedEventTimestampMs = null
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
        // A delayed device boundary must not clear Activity events already
        // observed at a later timestamp.
        val latestAppliedTimestamp = current.latestAppliedEventTimestampMs
        if (eventTimestampMs != null && latestAppliedTimestamp != null &&
            eventTimestampMs < latestAppliedTimestamp
        ) return
        current.clear()
        current.latestDeviceResetTimestampMs = eventTimestampMs
        current.latestAppliedEventTimestampMs = eventTimestampMs
        return
    }
    // Events from before the latest device restart cannot resurrect old pages.
    val deviceResetTimestamp = current.latestDeviceResetTimestampMs
    if (eventTimestampMs != null && deviceResetTimestamp != null &&
        eventTimestampMs < deviceResetTimestamp
    ) return

    when {
        isUsageActivityResumedEvent(eventType, sdkInt) -> {
            val latestEventAt = current.latestLifecycleEventAtMsByActivityKey[activityKey]
            if (latestEventAt == null || eventTimestampMs == null || eventTimestampMs >= latestEventAt) {
                if (sdkInt < Build.VERSION_CODES.Q) {
                    // Before Android 10, foreground events supersede older state.
                    resumed.clear()
                    pausedVisible.clear()
                    current.latestLifecycleEventAtMsByActivityKey.clear()
                } else {
                    pausedVisible.remove(activityKey)
                }
                // Set membership makes repeated RESUMED events idempotent.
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
                if (sdkInt >= Build.VERSION_CODES.Q) {
                    // PAUSED remains visible until STOPPED; repeated PAUSED is idempotent.
                    pausedVisible.add(activityKey)
                }
                if (eventTimestampMs != null) {
                    current.latestLifecycleEventAtMsByActivityKey[activityKey] = eventTimestampMs
                } else {
                    current.latestLifecycleEventAtMsByActivityKey.remove(activityKey)
                }
            }
        }
        isUsageActivityStoppedEvent(eventType, sdkInt) -> {
            if (className == null) {
                val packagePrefix = "$packageName\u0000"
                // A package-level STOPPED record has no Activity identity. Apply it
                // only to Activity records that are not newer than this event;
                // otherwise a delayed old STOPPED could erase a newer RESUMED page.
                val packageActivityKeys = (resumed + pausedVisible +
                    current.latestLifecycleEventAtMsByActivityKey.keys)
                    .filter { it.startsWith(packagePrefix) }
                packageActivityKeys.forEach { key ->
                    val latestEventAt = current.latestLifecycleEventAtMsByActivityKey[key]
                    if (latestEventAt == null || eventTimestampMs == null ||
                        eventTimestampMs >= latestEventAt
                    ) {
                        resumed.remove(key)
                        pausedVisible.remove(key)
                        if (eventTimestampMs != null) {
                            current.latestLifecycleEventAtMsByActivityKey[key] = eventTimestampMs
                        } else {
                            current.latestLifecycleEventAtMsByActivityKey.remove(key)
                        }
                    }
                }
            } else {
                // Older lifecycle events must never replace a newer event for this Activity class.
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
    if (eventTimestampMs != null) {
        val previousTimestamp = current.latestAppliedEventTimestampMs
        if (previousTimestamp == null || eventTimestampMs > previousTimestamp) {
            current.latestAppliedEventTimestampMs = eventTimestampMs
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
