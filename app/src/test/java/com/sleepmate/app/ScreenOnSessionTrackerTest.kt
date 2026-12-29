package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOnSessionTrackerTest {
    @Test
    fun repeatedScreenOnDoesNotRestartTheCurrentSession() {
        var now = 10_000L
        val tracker = ScreenOnSessionTracker { now }

        assertEquals(0L, tracker.start())
        now += 30_000L
        assertEquals(30_000L, tracker.elapsedDurationMs())
        assertEquals(30_000L, tracker.start())
        now += 5_000L
        assertEquals(35_000L, tracker.elapsedDurationMs())
    }

    @Test
    fun screenOffResetsAndTheNextScreenOnStartsANewSession() {
        var now = 50_000L
        val tracker = ScreenOnSessionTracker { now }

        tracker.start()
        now += 90_000L
        assertEquals(90_000L, tracker.elapsedDurationMs())

        tracker.reset()
        assertFalse(tracker.isTracking)
        assertEquals(0L, tracker.elapsedDurationMs())

        now += 10_000L
        assertEquals(0L, tracker.start())
        now += 2_000L
        assertTrue(tracker.isTracking)
        assertEquals(2_000L, tracker.elapsedDurationMs())
    }

    @Test
    fun elapsedDurationNeverBecomesNegative() {
        var now = 100L
        val tracker = ScreenOnSessionTracker { now }
        tracker.start()
        now = 50L
        assertEquals(0L, tracker.elapsedDurationMs())
    }
}
