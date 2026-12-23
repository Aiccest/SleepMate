package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * These tests document what the reducer can and cannot infer when Android
 * omits lifecycle events. They deliberately do not claim that a retained
 * PAUSED Activity is physically visible on screen.
 */
class UsageEventMissingLifecycleEvidenceTest {
    @Test
    fun pausedSelectedActivityWithoutStoppedRemainsInReducerVisibilitySet() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "launcher", "Home", Build.VERSION_CODES.Q)

        // This is retained reducer evidence, not proof the window is still visible.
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
    fun pausedSelectedActivityWithoutStoppedAlsoSurvivesAnotherAppResume() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", Build.VERSION_CODES.Q)

        assertTrue(state.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(1, state.pausedVisibleCounts["selected\u0000Reader"])
    }

    @Test
    fun stoppedWithoutPriorPausedDoesNotCloseResumedCount() {
        val state = UsageActivityState()
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", Build.VERSION_CODES.Q)
        reduceUsageActivityState(state, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader", Build.VERSION_CODES.Q)

        // STOPPED is intentionally not allowed to consume a possibly newer
        // same-class RESUMED instance because UsageEvents exposes no instance ID.
        assertEquals(1, state.resumedCounts["selected\u0000Reader"])
        assertTrue(state.visibleActivityKeys.contains("selected\u0000Reader"))
    }
}
