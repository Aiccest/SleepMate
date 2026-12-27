package com.sleepmate.app

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Build
import android.os.SystemClock

/** Immutable measurements from one completed UsageEvents query. */
internal data class UsageEventsQuerySummary(
    val queryStartTimestampMs: Long,
    val queryEndTimestampMs: Long,
    val queryCallElapsedMs: Long,
    val eventReadElapsedMs: Long,
    val rawEventCount: Int,
    val lifecycleEventCount: Int,
    val recentLifecycleEvents: String
)

/**
 * Reads the public UsageEvents stream and converts it to immutable snapshots.
 *
 * It owns no foreground-state policy: timeout/failure handling, replay, lifecycle
 * reduction, UNKNOWN transitions, and protection decisions stay with the caller.
 */
internal class UsageEventsSnapshotReader(
    private val queryExecutor: UsageEventsQueryExecutor<List<UsageEventSnapshot>?>
) {
    fun read(
        queryManager: UsageStatsManager,
        startTime: Long,
        endTime: Long,
        timeoutMs: Long,
        sampleLimit: Int,
        onQuerySummary: (UsageEventsQuerySummary) -> Unit
    ): UsageEventsQueryExecutor.Outcome<List<UsageEventSnapshot>?> =
        queryExecutor.execute(timeoutMs) {
            val queryCallStartedAt = SystemClock.elapsedRealtime()
            val events = queryManager.queryEvents(startTime, endTime)
            val queryCallElapsedMs = SystemClock.elapsedRealtime() - queryCallStartedAt
            if (events == null) return@execute null

            val eventReadStartedAt = SystemClock.elapsedRealtime()
            val snapshots = ArrayList<UsageEventSnapshot>()
            val lifecycleEventSamples = ArrayDeque<String>(sampleLimit)
            var rawEventCount = 0
            var lifecycleEventCount = 0
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                rawEventCount++
                val relevantLifecycleEvent =
                    isUsageActivityResumedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                        isUsageActivityPausedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                        isUsageActivityStoppedEvent(event.eventType, Build.VERSION.SDK_INT) ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            (event.eventType == UsageEvents.Event.DEVICE_SHUTDOWN ||
                                event.eventType == UsageEvents.Event.DEVICE_STARTUP))
                if (!relevantLifecycleEvent) continue

                lifecycleEventCount++
                snapshots += UsageEventSnapshot(
                    event.timeStamp,
                    event.eventType,
                    event.packageName,
                    event.className
                )
                if (lifecycleEventSamples.size == sampleLimit) lifecycleEventSamples.removeFirst()
                lifecycleEventSamples.addLast(
                    "t=${event.timeStamp},type=${event.eventType},package=${event.packageName ?: "null"},class=${event.className ?: "null"}"
                )
            }
            val eventReadElapsedMs = SystemClock.elapsedRealtime() - eventReadStartedAt
            if (lifecycleEventCount > 0 || queryCallElapsedMs >= 250L || eventReadElapsedMs >= 250L) {
                onQuerySummary(
                    UsageEventsQuerySummary(
                        queryStartTimestampMs = startTime,
                        queryEndTimestampMs = endTime,
                        queryCallElapsedMs = queryCallElapsedMs,
                        eventReadElapsedMs = eventReadElapsedMs,
                        rawEventCount = rawEventCount,
                        lifecycleEventCount = lifecycleEventCount,
                        recentLifecycleEvents = lifecycleEventSamples.joinToString(" | ")
                    )
                )
            }
            snapshots
        }
}