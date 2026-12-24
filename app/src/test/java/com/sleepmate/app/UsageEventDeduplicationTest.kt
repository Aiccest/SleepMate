package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageEventDeduplicationTest {
    @Test
    fun usageEventIdentityDistinguishesNullAndEmptyActivityClasses() {
        assertEquals("123:2:pkg:<null>", usageEventDeduplicationBaseKey(123L, 2, "pkg", null))
        assertEquals("123:2:pkg:", usageEventDeduplicationBaseKey(123L, 2, "pkg", ""))
    }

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
    fun repeatedSameClassLifecycleEventsAreIdempotent() {
        val state = UsageActivityState()
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg", "Main", Build.VERSION_CODES.Q) }
        assertEquals(setOf("pkg\u0000Main"), state.resumedActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q)
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q) }
        assertTrue(state.resumedActivityKeys.isEmpty())
        assertEquals(setOf("pkg\u0000Main"), state.pausedVisibleActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "pkg", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.visibleActivityKeys.isEmpty())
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
        assertEquals(whole.visibleActivityKeys, split.visibleActivityKeys)
        assertEquals(listOf("pkg.a\u0000A"), whole.resumedCounts.keys.toList())
        assertTrue(whole.visibleActivityKeys.contains("pkg.b\u0000B"))
    }

    @Test
    fun pausedSelectedActivityRemainsVisibleWhileAnotherAppIsResumed() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "xhs", "MainActivity", Build.VERSION_CODES.Q)

        assertEquals("xhs\u0000MainActivity", state.latestActivityKey)
        assertTrue(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
        assertTrue(state.visibleActivityKeys.contains("xhs\u0000MainActivity"))
    }

    @Test
    fun stoppedRemovesPausedActivityVisibility() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
    }

    @Test
    fun stoppedWithoutPauseAlsoRemovesActivityVisibility() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
        assertFalse(state.resumedCounts.containsKey("browser\u0000BrowserActivity"))
    }

    @Test
    fun stoppedRemovesActivityClassStateWithoutInstanceTracking() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
        assertTrue(state.resumedActivityKeys.isEmpty())
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
    }
    @Test
    fun stoppedWithoutPauseRemovesSameClassState() {
        val state = UsageActivityState()
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q) }
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
    }
    @Test
    fun repeatedStoppedAndPausedEventsDoNotAccumulateState() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q) }
        assertEquals(setOf("browser\u0000BrowserActivity"), state.pausedVisibleActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertTrue(state.visibleActivityKeys.isEmpty())
    }
    @Test
    fun pausedEventAtReplayWindowStartRemainsVisibleUntilStopped() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertTrue(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))

        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
    }

    @Test
    fun legacyBackgroundEventEndsVisibilityBecauseStoppedIsUnavailable() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "browser", "BrowserActivity", Build.VERSION_CODES.P)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_BACKGROUND, "browser", "BrowserActivity", Build.VERSION_CODES.P)

        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
    }

    @Test
    fun deviceRestartClearsVisibleAndResumedActivityState() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.DEVICE_SHUTDOWN, "android", null, Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.isEmpty())
        assertTrue(state.resumedCounts.isEmpty())
        assertTrue(state.pausedVisibleCounts.isEmpty())
    }

    @Test
    fun stoppedClearsRepeatedPausedVisibility() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        repeat(2) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q) }
        assertEquals(setOf("browser\u0000BrowserActivity"), state.pausedVisibleActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
    }
    @Test
    fun stoppedEventIsOnlyUsedOnAndroid10AndLater() {
        assertTrue(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.Q))
        assertFalse(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.P))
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
    fun splitScreenSelectedActivityRemainsEligibleWhileAnotherAppIsResumed() {
        val state = UsageActivityState()
        val selected = setOf("browser")
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "launcher", "HomeActivity", Build.VERSION_CODES.Q)

        val selectedVisibleActivities = state.visibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        assertTrue(selectedVisibleActivities.contains("browser\u0000BrowserActivity"))
        assertTrue(selectedVisibleActivities.isNotEmpty())
        assertEquals("launcher\u0000HomeActivity", state.latestActivityKey)
    }

    @Test
    fun simultaneousResumedActivitiesKeepSelectedSplitScreenWindowVisible() {
        val state = UsageActivityState()
        val selected = setOf("browser")
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "video", "VideoActivity", Build.VERSION_CODES.Q)

        val selectedVisibleActivities = state.visibleActivityKeys
            .filter { it.substringBefore('\u0000') in selected }
        assertTrue(selectedVisibleActivities.contains("browser\u0000BrowserActivity"))
        assertTrue(selectedVisibleActivities.isNotEmpty())
        assertEquals("video\u0000VideoActivity", state.latestActivityKey)
    }

    @Test
    fun resumingExistingActivityClassMovesItToLatestPosition() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg.a", "A", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg.b", "B", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg.a", "A", Build.VERSION_CODES.Q)

        assertEquals("pkg.a\u0000A", state.latestActivityKey)
        assertEquals(setOf("pkg.a\u0000A", "pkg.b\u0000B"), state.resumedActivityKeys)
    }
    @Test
    fun selectedAppCoveredByAnotherResumedSplitScreenAppRemainsActive() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.contains("selected\u0000Reader"))
        assertTrue(
            isSelectedAppActiveForSdk(
                Build.VERSION_CODES.Q,
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected"),
                state.visibleActivityKeys
            )
        )
    }

    @Test
    fun selectedAppResumingAgainInSplitScreenRestoresActiveState() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)

        assertTrue(
            isSelectedAppActiveForSdk(
                Build.VERSION_CODES.Q,
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected"),
                state.visibleActivityKeys
            )
        )
    }

    @Test
    fun multipleResumedSplitScreenActivitiesKeepSelectedAppActive() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertTrue(
            isSelectedAppActiveForSdk(
                Build.VERSION_CODES.Q,
                state.latestActivityKey?.substringBefore('\u0000'),
                setOf("selected"),
                state.visibleActivityKeys
            )
        )
    }


    @Test
    fun olderStoppedDoesNotRemoveNewerResumedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 200L)
        assertTrue(state.resumedCounts.containsKey("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun olderPausedDoesNotReplaceNewerResumedActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 200L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 250L)
        assertTrue(state.resumedCounts.containsKey("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun selectedAppRemainsActiveWhilePausedActivityIsVisibleInSplitScreen() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q, 200L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q, 300L)
        assertTrue(isSelectedAppActiveForSdk(
            Build.VERSION_CODES.Q,
            state.latestActivityKey?.substringBefore('\u0000'),
            setOf("selected"),
            state.visibleActivityKeys
        ))
    }

}
