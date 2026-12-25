package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageEventDeduplicationTest {
    @Test
    fun identicalTimestampEventsKeepTheirMultiplicity() {
        val base = "12345:RESUMED:com.example:MainActivity"
        assertEquals(
            listOf("$base:0", "$base:1", "$base:2"),
            buildUsageEventDeduplicationKeys(listOf(base, base, base))
        )
    }

    @Test
    fun repeatedOverlappingBatchProducesStableKeys() {
        val first = "12345:RESUMED:com.example:MainActivity"
        val second = "12345:PAUSED:com.example:MainActivity"
        val later = "12346:RESUMED:com.example:DetailActivity"
        val initialBatch = listOf(first, first, second)
        val overlappingBatch = initialBatch + later

        assertEquals(
            buildUsageEventDeduplicationKeys(initialBatch),
            buildUsageEventDeduplicationKeys(overlappingBatch).take(initialBatch.size)
        )
    }

    @Test
    fun distinctEventMetadataRemainsDistinct() {
        val first = "12345:RESUMED:com.example:MainActivity"
        val second = "12345:RESUMED:com.example:DetailActivity"
        assertEquals(
            listOf("$first:0", "$second:0"),
            buildUsageEventDeduplicationKeys(listOf(first, second))
        )
    }

    @Test
    fun denseOverlapWindowRetainsAllEventsBeyondFormerCap() {
        val base = "12345:RESUMED:com.example:MainActivity"
        val keys = buildUsageEventDeduplicationKeys(List(256) { base })
        val retained = LinkedHashSet(keys)

        pruneUsageEventDeduplicationKeys(retained, 12345L)

        assertEquals(256, retained.size)
    }

    @Test
    fun pruningRemovesOnlyEventsOlderThanOverlapBoundary() {
        val retained = linkedSetOf(
            "999:RESUMED:com.example:MainActivity:0",
            "1000:RESUMED:com.example:MainActivity:0",
            "1001:PAUSED:com.example:MainActivity:0"
        )

        pruneUsageEventDeduplicationKeys(retained, 1000L)

        assertEquals(
            linkedSetOf(
                "1000:RESUMED:com.example:MainActivity:0",
                "1001:PAUSED:com.example:MainActivity:0"
            ),
            retained
        )
    }

    @Test
    fun legacyLifecycleEventsAreUsedBeforeAndroid10() {
        assertTrue(
            isUsageActivityResumedEvent(
                UsageEvents.Event.MOVE_TO_FOREGROUND,
                Build.VERSION_CODES.P
            )
        )
        assertTrue(
            isUsageActivityPausedEvent(
                UsageEvents.Event.MOVE_TO_BACKGROUND,
                Build.VERSION_CODES.P
            )
        )
        assertFalse(isUsageActivityResumedEvent(-1, Build.VERSION_CODES.P))
    }

    @Test
    fun modernLifecycleEventsAreUsedOnAndroid10AndLater() {
        assertTrue(
            isUsageActivityResumedEvent(
                UsageEvents.Event.ACTIVITY_RESUMED,
                Build.VERSION_CODES.Q
            )
        )
        assertTrue(
            isUsageActivityPausedEvent(
                UsageEvents.Event.ACTIVITY_PAUSED,
                Build.VERSION_CODES.Q
            )
        )
        assertFalse(isUsageActivityResumedEvent(-1, Build.VERSION_CODES.Q))
    }

    @Test
    fun activityStateFallsBackToEarlierStillResumedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg.a", "A", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg.b", "B", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg.b", "B", Build.VERSION_CODES.Q)
        assertEquals("pkg.a\u0000A", state.latestActivityKey)
        assertEquals(1, state.resumedCounts["pkg.a\u0000A"])
        assertFalse(state.resumedCounts.containsKey("pkg.b\u0000B"))
    }

    @Test
    fun sameActivityClassPreservesOverlappingInstanceCount() {
        val state = UsageActivityState()
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg", "Main", Build.VERSION_CODES.Q) }
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q)
        assertEquals(1, state.resumedCounts["pkg\u0000Main"])
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.resumedCounts.isEmpty())
        assertEquals(null, state.latestActivityKey)
    }

    @Test
    fun deviceRestartClearsReconstructedActivities() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.DEVICE_SHUTDOWN, "android", null, Build.VERSION_CODES.Q)
        assertTrue(state.resumedCounts.isEmpty())
        assertEquals(null, state.latestActivityKey)
    }

    @Test
    fun replayingWholeBatchMatchesHistoryThenIncrementalBatch() {
        val events = listOf(
            Triple(UsageEvents.Event.ACTIVITY_RESUMED, "pkg.a", "A"),
            Triple(UsageEvents.Event.ACTIVITY_RESUMED, "pkg.b", "B"),
            Triple(UsageEvents.Event.ACTIVITY_PAUSED, "pkg.b", "B"),
            Triple(UsageEvents.Event.ACTIVITY_RESUMED, "pkg.a", "A")
        )
        fun replay(items: List<Triple<Int, String, String?>>): UsageActivityState {
            val state = UsageActivityState()
            items.forEach { event ->
                reduceUsageActivityState(state, event.first, event.second, event.third, Build.VERSION_CODES.Q)
            }
            return state
        }
        val whole = replay(events)
        val split = replay(events.take(2)).also { history ->
            events.drop(2).forEach { event ->
                reduceUsageActivityState(history, event.first, event.second, event.third, Build.VERSION_CODES.Q)
            }
        }
        assertEquals(whole.latestActivityKey, split.latestActivityKey)
        assertEquals(whole.resumedCounts, split.resumedCounts)
        assertEquals(listOf("pkg.a\u0000A"), whole.resumedCounts.keys.toList())
    }

    @Test
    fun usageEventQueryDetectsOnlyRollbacksThatInvalidateOverlapWindow() {
        assertFalse(hasUsageEventQueryClockRollback(0L, 100L, 5L))
        assertFalse(hasUsageEventQueryClockRollback(100L, 95L, 5L))
        assertFalse(hasUsageEventQueryClockRollback(100L, 96L, 5L))
        assertTrue(hasUsageEventQueryClockRollback(100L, 94L, 5L))
        assertFalse(hasUsageEventQueryClockRollback(100L, 101L, 5L))
    }
    @Test
    fun smallWallClockRollbackDoesNotMoveIncrementalQueryAnchorBackwards() {
        assertEquals(100L, advanceUsageEventQueryAnchor(100L, 96L))
        assertEquals(101L, advanceUsageEventQueryAnchor(100L, 101L))
        assertEquals(100L, advanceUsageEventQueryAnchor(0L, 100L))
    }


    @Test
    fun pausedVisibleSelectedAppIsInactiveWhenAnotherSplitScreenAppResumes() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.contains("selected\u0000Reader"))
        assertFalse(
            isSelectedAppActive(
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected")
            )
        )
    }

    @Test
    fun selectedAppBecomesActiveAgainAfterItResumesInSplitScreen() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)

        assertTrue(
            isSelectedAppActive(
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected")
            )
        )
    }

    @Test
    fun latestResumedSplitScreenAppDeterminesSelectedForeground() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertFalse(
            isSelectedAppActive(
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected")
            )
        )
    }

    @Test
    fun legacyForegroundUsesLatestResumedPackageEvenIfOldVisibilityWasNotClosed() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "selected", "Reader", Build.VERSION_CODES.P)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "launcher", "Home", Build.VERSION_CODES.P)

        assertFalse(
            isSelectedAppActive(
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected")
            )
        )
    }

    @Test
    fun stoppedClosesOnlyOnePausedSameClassInstance() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertTrue(state.pausedVisibleCounts.isEmpty())
    }

    @Test
    fun stoppedClearsRepeatedPausedCountsWhenNoResumedInstanceRemains() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertEquals(2, state.pausedVisibleCounts["browser\u0000BrowserActivity"])
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
        assertFalse(state.pausedVisibleCounts.containsKey("browser\u0000BrowserActivity"))
    }


    @Test
    fun lateStoppedEventDoesNotConsumeNewSameClassResumedInstance() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)

        // The old instance's STOPPED arrives after the new instance resumed.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleCounts.isEmpty())
    }

    @Test
    fun stoppedWithoutClassNameDoesNotClearResumedActivitiesInPackage() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null, Build.VERSION_CODES.Q)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun stoppedEventIsIgnoredBeforeAndroid10() {
        assertFalse(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.P))
        assertTrue(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.Q))
    }


    @Test
    fun lifecycleTimestampsAreIndependentAcrossActivityClasses() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Detail", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertEquals(1, state.resumedCounts["reader\u0000Detail"])
        assertFalse(state.resumedCounts.containsKey("reader\u0000Main"))
        assertTrue(state.pausedVisibleCounts.containsKey("reader\u0000Main"))
        assertEquals(300L, state.lastLifecycleTimestampByActivity["reader\u0000Detail"])
        assertEquals(200L, state.lastLifecycleTimestampByActivity["reader\u0000Main"])
    }

    @Test
    fun latestResumedActivityUsesLifecycleTimestampNotArrivalOrder() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 300L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Detail",
            Build.VERSION_CODES.Q, 200L
        )

        // Detail arrived last, but Main has the newer lifecycle timestamp.
        assertEquals("reader\\u0000Main", state.latestActivityKey)
    }

    @Test
    fun olderPausedCannotOverrideNewerResumedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        val stalePauseAccepted = reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 200L
        )

        assertFalse(stalePauseAccepted)
        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertEquals(1, state.pausedVisibleCounts["reader\u0000Main"])
        assertEquals(300L, state.lastLifecycleTimestampByActivity["reader\u0000Main"])
    }

    @Test
    fun olderResumedCannotOverrideNewerPausedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        val staleResumeAccepted = reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 200L
        )

        assertFalse(staleResumeAccepted)
        assertFalse(state.resumedCounts.containsKey("reader\u0000Main"))
        assertTrue(state.pausedVisibleCounts.containsKey("reader\u0000Main"))
        assertEquals(300L, state.lastLifecycleTimestampByActivity["reader\u0000Main"])
    }

    @Test
    fun classlessStoppedDoesNotClearKnownResumedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null, Build.VERSION_CODES.Q, 200L)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun equalTimestampLifecycleEventsPreserveSameClassMultiplicity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 100L)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertEquals(1, state.pausedVisibleCounts["reader\u0000Main"])
    }

    @Test
    fun olderStoppedCannotConsumeNewerSameClassResumedInstance() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertEquals(1, state.pausedVisibleCounts["reader\u0000Main"])
    }

    @Test
    fun legacyLifecycleRejectsOlderForegroundAfterBackground() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main", Build.VERSION_CODES.P, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_BACKGROUND, "reader", "Main", Build.VERSION_CODES.P, 400L)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "video", "Player", Build.VERSION_CODES.P, 350L)

        assertTrue(state.resumedCounts.isEmpty())
        assertEquals(400L, state.lastLegacyLifecycleTimestamp)
    }

}
