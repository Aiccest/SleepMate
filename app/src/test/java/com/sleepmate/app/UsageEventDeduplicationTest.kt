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
    fun timestampAndCompleteEventKeyMustMatchForDeduplication() {
        val first = usageEventDeduplicationBaseKey(
            12345L, UsageEvents.Event.ACTIVITY_RESUMED, "com.example", "MainActivity"
        )
        val differentTimestamp = usageEventDeduplicationBaseKey(
            12346L, UsageEvents.Event.ACTIVITY_RESUMED, "com.example", "MainActivity"
        )
        val differentType = usageEventDeduplicationBaseKey(
            12345L, UsageEvents.Event.ACTIVITY_PAUSED, "com.example", "MainActivity"
        )
        val differentPackage = usageEventDeduplicationBaseKey(
            12345L, UsageEvents.Event.ACTIVITY_RESUMED, "com.other", "MainActivity"
        )
        val differentClass = usageEventDeduplicationBaseKey(
            12345L, UsageEvents.Event.ACTIVITY_RESUMED, "com.example", "OtherActivity"
        )

        assertEquals(
            listOf("$first:0", "$differentTimestamp:0", "$differentType:0", "$differentPackage:0", "$differentClass:0"),
            buildUsageEventDeduplicationKeys(
                listOf(first, differentTimestamp, differentType, differentPackage, differentClass)
            )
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
        assertTrue(state.resumedActivityKeys.contains("pkg.a\u0000A"))
        assertFalse(state.resumedActivityKeys.contains("pkg.b\u0000B"))
    }

    @Test
    fun repeatedSameClassResumeAndPauseEventsRemainIdempotent() {
        val state = UsageActivityState()
        repeat(3) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg", "Main", Build.VERSION_CODES.Q) }
        assertEquals(setOf("pkg\u0000Main"), state.resumedActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q)
        repeat(3) { reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "pkg", "Main", Build.VERSION_CODES.Q) }
        assertTrue(state.resumedActivityKeys.isEmpty())
        assertEquals(setOf("pkg\u0000Main"), state.pausedVisibleActivityKeys)
        assertEquals(null, state.latestActivityKey)
    }

    @Test
    fun deviceShutdownClearsAllActivityStatesRegardlessOfActivityTimestamp() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 700L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "video", "Player",
            Build.VERSION_CODES.Q, 800L
        )

        reduceUsageActivityState(
            state, UsageEvents.Event.DEVICE_SHUTDOWN, "android", null,
            Build.VERSION_CODES.Q, 650L
        )

        assertTrue(state.resumedActivityKeys.isEmpty())
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
        assertTrue(state.visibleActivityKeys.isEmpty())
        assertTrue(state.lastLifecycleTimestampByActivity.isEmpty())
        assertEquals(null, state.latestActivityKey)
    }

    @Test
    fun deviceStartupClearsAllActivityStatesRegardlessOfActivityTimestamp() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 500L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "video", "Player",
            Build.VERSION_CODES.Q, 900L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.DEVICE_STARTUP, "android", null,
            Build.VERSION_CODES.Q, 600L
        )

        assertTrue(state.resumedActivityKeys.isEmpty())
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
        assertTrue(state.visibleActivityKeys.isEmpty())
        assertTrue(state.lastLifecycleTimestampByActivity.isEmpty())
        assertEquals(null, state.latestActivityKey)
    }

    @Test
    fun latestResumedActivityUsesEventTimeAcrossDifferentClasses() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 300L
        )
        // A delayed event from another Activity class is processed afterwards.
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "launcher", "Home",
            Build.VERSION_CODES.Q, 100L
        )

        assertEquals("reader\u0000Main", state.latestActivityKey)
    }

    @Test
    fun deviceRestartClearsReconstructedActivities() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "pkg", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.DEVICE_SHUTDOWN, "android", null, Build.VERSION_CODES.Q)
        assertTrue(state.resumedActivityKeys.isEmpty())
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
        assertEquals(whole.resumedActivityKeys, split.resumedActivityKeys)
        assertEquals(whole.pausedVisibleActivityKeys, split.pausedVisibleActivityKeys)
        assertEquals(listOf("pkg.a\u0000A"), whole.resumedActivityKeys.toList())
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
    fun pausedVisibleSelectedAppRemainsActiveWhenAnotherSplitScreenAppResumes() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            true,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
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

        assertEquals(
            true,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun selectedPackageRemainsActiveWhenDifferentPackageIsAlsoResumed() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertEquals(
            true,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun multipleResumedActivitiesFromSameSelectedPackageRemainSelected() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Player", Build.VERSION_CODES.Q)

        assertEquals(
            true,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun multipleSelectedPackagesResumedAreStillSelectedForeground() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected.reader", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected.video", "Video", Build.VERSION_CODES.Q)

        assertEquals(
            true,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected.reader", "selected.video"))
        )
    }

    @Test
    fun multipleNonSelectedPackagesResumedAreStillOtherForeground() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other.reader", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other.video", "Video", Build.VERSION_CODES.Q)

        assertEquals(
            false,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun noResumedActivityIsNotMistakenForAnotherApp() {
        assertEquals(
            null,
            isSelectedAppVisible(emptySet(), setOf("selected"))
        )
    }

    @Test
    fun oneResumedNonSelectedPackageIsOtherApp() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertEquals(
            false,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun legacyForegroundUsesLatestResumedPackageEvenIfOldVisibilityWasNotClosed() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "selected", "Reader", Build.VERSION_CODES.P)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "launcher", "Home", Build.VERSION_CODES.P)

        assertEquals(
            false,
            isSelectedAppVisible(state.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun stoppedRemovesPausedSameClassVisibility() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.resumedActivityKeys.isEmpty())
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
    }

    @Test
    fun repeatedResumePauseCyclesDoNotAccumulateStaleVisibleInstances() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))

        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))

        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q)
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
        assertTrue(state.resumedActivityKeys.isEmpty())
    }

    @Test
    fun repeatedPausedAndStoppedEventsDoNotAccumulateOrLeaveVisibility() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertEquals(setOf("browser\u0000BrowserActivity"), state.pausedVisibleActivityKeys)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "browser", "BrowserActivity", Build.VERSION_CODES.Q)

        assertFalse(state.visibleActivityKeys.contains("browser\u0000BrowserActivity"))
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
    }


    @Test
    fun stoppedWithoutPausedClearsResumedActivityState() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertFalse(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
        assertTrue(state.resumedCounts.isEmpty())
    }

    @Test
    fun activityCanBecomeVisibleAgainAfterStoppedClearsPreviousResume() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 200L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)

        assertEquals(1, state.resumedCounts["reader\u0000Main"])
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
    }

    @Test
    fun olderStoppedDoesNotRemoveActivityResumedAgainAfterPause() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)

        // The old instance's STOPPED is processed after the newer RESUMED.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertTrue(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun stoppedWithoutClassNameClearsAllActivityStatesInMatchingPackageOnly() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Detail", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q, 200L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null, Build.VERSION_CODES.Q, 250L)

        assertFalse(state.resumedActivityKeys.any { it.startsWith("reader\u0000") })
        assertFalse(state.pausedVisibleActivityKeys.any { it.startsWith("reader\u0000") })
        assertTrue(state.resumedActivityKeys.contains("other\u0000Video"))
        assertTrue(state.visibleActivityKeys.contains("other\u0000Video"))
    }

    @Test
    fun packageStoppedClearsOnlyActivitiesNotNewerThanItsTimestamp() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Detail", Build.VERSION_CODES.Q, 300L)

        // The package STOPPED closes Main (100), but preserves Detail (300).
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null, Build.VERSION_CODES.Q, 200L)

        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.resumedActivityKeys.contains("reader\u0000Detail"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Detail"))

        // A delayed old RESUMED cannot resurrect Main after package STOPPED.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun staleLegacyForegroundAfterBackgroundIsRejectedWhenNoActivityIsResumed() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main",
            Build.VERSION_CODES.P, 500L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_FOREGROUND, "video", "Player",
            Build.VERSION_CODES.P, 600L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_BACKGROUND, "video", "Player",
            Build.VERSION_CODES.P, 700L
        )

        // No Activity is resumed now, but the Legacy timeline still knows 700ms
        // is newer than this delayed foreground event.
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main",
            Build.VERSION_CODES.P, 550L
        )

        assertTrue(state.resumedActivityKeys.isEmpty())
        assertEquals(700L, state.lastLegacyLifecycleTimestamp)
    }

    @Test
    fun legacyOrderingDoesNotBecomeAnAndroid10ActivityTimestampWatermark() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_BACKGROUND, "legacy", "Page",
            Build.VERSION_CODES.P, 900L
        )

        // Android 10+ still judges this event against its own Activity history,
        // not the Legacy-only ordering marker.
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "modern", "Page",
            Build.VERSION_CODES.Q, 800L
        )

        assertTrue(state.resumedActivityKeys.contains("modern\u0000Page"))
        assertEquals(900L, state.lastLegacyLifecycleTimestamp)
    }

    @Test
    fun staleLegacyForegroundEventCannotReplaceNewerForegroundApp() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main",
            Build.VERSION_CODES.P, 300L
        )

        reduceUsageActivityState(
            state, UsageEvents.Event.MOVE_TO_FOREGROUND, "launcher", "Home",
            Build.VERSION_CODES.P, 200L
        )

        assertEquals(setOf("reader\u0000Main"), state.resumedActivityKeys)
        assertEquals("reader\u0000Main", state.latestActivityKey)
    }

    @Test
    fun stalePackageLevelStoppedDoesNotEraseAnyNewerActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 100L
        )

        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null,
            Build.VERSION_CODES.Q, 90L
        )

        assertTrue(state.resumedActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun olderResumedDoesNotReplaceNewerPausedState() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 300L)

        // A delayed older RESUMED must not resurrect a page after a newer PAUSED.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertFalse(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun olderPausedDoesNotRemoveActivityResumedAgainAfterPause() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 150L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 300L)

        // An older PAUSED delivered after the newer RESUMED must not replace it.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertTrue(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun selectedAppLatestResumedIsOne() {
        val selected = "selected\u0000Browser"
        val state = resolveSelectedAppForegroundState(
            setOf(selected, "other\u0000Home"),
            selected,
            setOf("selected")
        )
        assertEquals(SelectedAppForegroundState.FOREGROUND, state)
        assertEquals(true, state.isSelectedAppActive())
    }

    @Test
    fun selectedAppVisibleWhileAnotherAppResumedIsFakeOne() {
        val selected = "selected\u0000Browser"
        val latest = "launcher\u0000Home"
        val state = resolveSelectedAppForegroundState(
            setOf(selected, latest),
            latest,
            setOf("selected")
        )
        assertEquals(SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND, state)
        assertEquals(true, state.isSelectedAppActive())
    }

    @Test
    fun selectedAppNotVisibleIsZeroWhenAnotherAppIsVisible() {
        val other = "launcher\u0000Home"
        val state = resolveSelectedAppForegroundState(
            setOf(other),
            other,
            setOf("selected")
        )
        assertEquals(SelectedAppForegroundState.NOT_VISIBLE, state)
        assertEquals(false, state.isSelectedAppActive())
    }

    @Test
    fun completedEmptyVisibleSnapshotMeansSelectedAppIsNotVisible() {
        val state = resolveSelectedAppForegroundState(
            emptySet(),
            null,
            setOf("selected")
        )
        assertEquals(SelectedAppForegroundState.NOT_VISIBLE, state)
        assertEquals(false, state.isSelectedAppActive())
    }

    @Test
    fun selectedAppWithStaleResumedCountButOtherLatestResumeMapsToFakeOne() {
        // Mirrors the reported snapshot: the browser still has a visible
        // lifecycle record, but the launcher is the most recently resumed app.
        val browser = "net.quetta.browser\u0000org.chromium.chrome.browser.ChromeTabbedActivity"
        val launcher = "com.miui.home\u0000Launcher"
        val state = resolveSelectedAppForegroundState(
            setOf(browser, launcher),
            launcher,
            setOf("net.quetta.browser")
        )
        assertEquals(SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND, state)
        assertEquals(true, state.isSelectedAppActive())
    }

    @Test
    fun selectedAppLifecycleTransitionsStayOneFakeOneAndZero() {
        val state = UsageActivityState()
        repeat(3) {
            reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        }
        assertEquals(
            SelectedAppForegroundState.FOREGROUND,
            resolveSelectedAppForegroundState(state.visibleActivityKeys, state.latestActivityKey, setOf("selected"))
        )

        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        repeat(2) {
            reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        }
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "launcher", "Home", Build.VERSION_CODES.Q)
        assertEquals(
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND,
            resolveSelectedAppForegroundState(state.visibleActivityKeys, state.latestActivityKey, setOf("selected"))
        )

        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader", Build.VERSION_CODES.Q)
        assertEquals(
            SelectedAppForegroundState.NOT_VISIBLE,
            resolveSelectedAppForegroundState(state.visibleActivityKeys, state.latestActivityKey, setOf("selected"))
        )
    }

    @Test
    fun stoppedEventIsIgnoredBeforeAndroid10() {
        assertFalse(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.P))
        assertTrue(isUsageActivityStoppedEvent(UsageEvents.Event.ACTIVITY_STOPPED, Build.VERSION_CODES.Q))
    }

    @Test
    fun activityTimestampForOnePackageDoesNotBlockAnotherPackagesCleanup() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "video", "Player", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "video", "Player", Build.VERSION_CODES.Q, 400L)

        // The package STOPPED is checked against reader's timestamp, not a global watermark.
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null, Build.VERSION_CODES.Q, 200L)

        assertFalse(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("video\u0000Player"))
    }

    @Test
    fun equalTimestampResumeUsesActualEventOrderForLatestActivity() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "video", "Player", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)

        assertEquals("reader\u0000Main", state.latestActivityKey)
    }

    @Test
    fun legacyEqualTimestampResumeDoesNotEraseActivityTimestampHistory() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main", Build.VERSION_CODES.P, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_BACKGROUND, "reader", "Main", Build.VERSION_CODES.P, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main", Build.VERSION_CODES.P, 300L)

        // A delayed older foreground event must still be rejected after the equal-time resume.
        reduceUsageActivityState(state, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main", Build.VERSION_CODES.P, 200L)

        assertEquals(300L, state.lastLifecycleTimestampByActivity["reader\u0000Main"])
        assertTrue(state.resumedActivityKeys.contains("reader\u0000Main"))
    }

    @Test
    fun staleActivityEventCannotResurrectPageAfterNewerStopped() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 100L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", "Main", Build.VERSION_CODES.Q, 300L)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main", Build.VERSION_CODES.Q, 200L)

        assertFalse(state.resumedActivityKeys.contains("reader\\u0000Main"))
        assertFalse(state.visibleActivityKeys.contains("reader\\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.isEmpty())
    }


    @Test
    fun historyReplayOverlapIsSkippedAndOnlyNewIncrementalEventIsReduced() {
        val state = UsageActivityState()
        val history = listOf(
            Triple(990L, UsageEvents.Event.ACTIVITY_RESUMED, "Reader"),
            Triple(1_000L, UsageEvents.Event.ACTIVITY_RESUMED, "Reader")
        )
        history.forEach { (timestamp, eventType, className) ->
            reduceUsageActivityState(
                state, eventType, "reader", className, Build.VERSION_CODES.Q, timestamp
            )
        }

        val overlapStart = 995L
        val processedKeys = LinkedHashSet<String>()
        val historyOccurrences = HashMap<String, Int>()
        history.filter { it.first >= overlapStart }.forEach { (timestamp, eventType, className) ->
            val baseKey = usageEventDeduplicationBaseKey(
                timestamp, eventType, "reader", className
            )
            val occurrence = historyOccurrences[baseKey] ?: 0
            historyOccurrences[baseKey] = occurrence + 1
            processedKeys.add("$baseKey:$occurrence")
        }
        pruneUsageEventDeduplicationKeys(processedKeys, overlapStart)

        // The next query returns the 1,000ms RESUMED again, followed by a new PAUSED.
        val incremental = listOf(
            Triple(1_000L, UsageEvents.Event.ACTIVITY_RESUMED, "Reader"),
            Triple(1_010L, UsageEvents.Event.ACTIVITY_PAUSED, "Reader")
        )
        val occurrences = HashMap<String, Int>()
        var duplicateCount = 0
        incremental.forEach { (timestamp, eventType, className) ->
            if (timestamp >= overlapStart) {
                val baseKey = usageEventDeduplicationBaseKey(
                    timestamp, eventType, "reader", className
                )
                val occurrence = occurrences[baseKey] ?: 0
                occurrences[baseKey] = occurrence + 1
                if (!processedKeys.add("$baseKey:$occurrence")) {
                    duplicateCount++
                    return@forEach
                }
            }
            reduceUsageActivityState(
                state, eventType, "reader", className, Build.VERSION_CODES.Q, timestamp
            )
        }

        assertEquals(1, duplicateCount)
        assertEquals(1, state.resumedCounts["reader\u0000Reader"])
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Reader"))
        assertEquals(2, processedKeys.size)
    }

    @Test
    fun delayedLifecycleEventsOutsideOverlapAreRejectedBySdkSpecificOrdering() {
        val modernState = UsageActivityState()
        reduceUsageActivityState(
            modernState, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 100L
        )
        reduceUsageActivityState(
            modernState, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main",
            Build.VERSION_CODES.Q, 150L
        )
        reduceUsageActivityState(
            modernState, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 300L
        )

        // This delayed PAUSED is older than the overlap window and therefore
        // reaches the reducer; the per-Activity timestamp must reject it.
        val modernOverlapStart = 295L
        val delayedModernEvent = Triple(
            200L, UsageEvents.Event.ACTIVITY_PAUSED, "Main"
        )
        if (delayedModernEvent.first < modernOverlapStart) {
            reduceUsageActivityState(
                modernState, delayedModernEvent.second, "reader", delayedModernEvent.third,
                Build.VERSION_CODES.Q, delayedModernEvent.first
            )
        }
        assertTrue(modernState.resumedActivityKeys.contains("reader\u0000Main"))
        assertTrue(modernState.pausedVisibleActivityKeys.contains("reader\u0000Main"))

        val legacyState = UsageActivityState()
        reduceUsageActivityState(
            legacyState, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader", "Main",
            Build.VERSION_CODES.P, 500L
        )
        reduceUsageActivityState(
            legacyState, UsageEvents.Event.MOVE_TO_FOREGROUND, "video", "Player",
            Build.VERSION_CODES.P, 600L
        )
        reduceUsageActivityState(
            legacyState, UsageEvents.Event.MOVE_TO_BACKGROUND, "video", "Player",
            Build.VERSION_CODES.P, 700L
        )

        // The delayed 550ms foreground event is outside the 5-second overlap;
        // the Legacy-wide lifecycle timestamp must prevent it reviving Reader.
        val legacyOverlapStart = 695L
        val delayedLegacyEvent = Triple(
            550L, UsageEvents.Event.MOVE_TO_FOREGROUND, "reader" to "Main"
        )
        if (delayedLegacyEvent.first < legacyOverlapStart) {
            reduceUsageActivityState(
                legacyState, delayedLegacyEvent.second,
                delayedLegacyEvent.third.first, delayedLegacyEvent.third.second,
                Build.VERSION_CODES.P, delayedLegacyEvent.first
            )
        }
        assertTrue(legacyState.resumedActivityKeys.isEmpty())
        assertEquals(700L, legacyState.lastLegacyLifecycleTimestamp)
    }


    @Test
    fun packageStoppedTimestampRejectsOlderEventForPreviouslyUnseenActivityClass() {
        val state = UsageActivityState()

        assertTrue(reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_STOPPED, "reader", null,
            Build.VERSION_CODES.Q, 200L
        ))
        assertFalse(reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "NewPage",
            Build.VERSION_CODES.Q, 150L
        ))
        assertFalse(state.visibleActivityKeys.contains("reader\u0000NewPage"))

        assertTrue(reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "NewPage",
            Build.VERSION_CODES.Q, 250L
        ))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000NewPage"))
    }

    @Test
    fun staleActivityLifecycleEventReturnsRejectedWithoutChangingState() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 300L
        )
        assertFalse(reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main",
            Build.VERSION_CODES.Q, 200L
        ))
        assertTrue(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertFalse(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
    }


    @Test
    fun missingStoppedLeavesPausedActivityVisibleAndDoesNotSelfHeal() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 100L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "reader", "Main",
            Build.VERSION_CODES.Q, 200L
        )

        // UsageEvents does not provide an instance ID or a reliable synthetic STOPPED.
        // This is a characterization of the public API boundary, not a self-healing test:
        // without STOPPED, the reducer must retain PAUSED visibility rather than guess.
        assertFalse(state.resumedActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.pausedVisibleActivityKeys.contains("reader\u0000Main"))
        assertTrue(state.visibleActivityKeys.contains("reader\u0000Main"))
        assertEquals(
            SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND,
            resolveSelectedAppForegroundState(
                state.visibleActivityKeys,
                state.latestActivityKey,
                setOf("reader")
            )
        )
    }

    @Test
    fun queryFailuresAreShownAsRetryingRatherThanPermissionErrors() {
        val outcomes = listOf(
            UsageEventsQueryExecutor.Outcome.TimedOut,
            UsageEventsQueryExecutor.Outcome.Busy,
            UsageEventsQueryExecutor.Outcome.Failed(IllegalStateException("query failed")),
            UsageEventsQueryExecutor.Outcome.Closed
        )
        outcomes.forEach { outcome ->
            assertEquals(
                ProtectionNotice.ForegroundUnknownReason.RETRYING,
                foregroundQueryFailureNotice(outcome)?.reason
            )
        }
    }

    @Test
    fun latestActivityKeyUsesLifecycleTimestampRatherThanEventArrivalOrder() {
        val state = UsageActivityState()
        // The newer lifecycle event arrives first, then an older event from another
        // Activity is delivered later. The older event must not become latest.
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "video", "Player",
            Build.VERSION_CODES.Q, 300L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "reader", "Main",
            Build.VERSION_CODES.Q, 200L
        )

        assertEquals("video\u0000Player", state.latestActivityKey)
    }
}
