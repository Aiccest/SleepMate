package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundMonitorSequenceTest {
    private fun applyLifecycle(
        state: UsageActivityState,
        event: Int,
        packageName: String,
        activity: String,
        timestamp: Long? = null
    ) {
        reduceUsageActivityState(
            state,
            event,
            packageName,
            activity,
            Build.VERSION_CODES.Q,
            timestamp
        )
    }

    @Test
    fun pausedSelectedActivityRemainsVisibleWhileOtherAppResumes() {
        val state = UsageActivityState()
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", 100L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", 200L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", 300L)

        assertEquals(true, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
        assertTrue(state.pausedVisibleActivityKeys.contains("selected\u0000Reader"))
    }

    @Test
    fun selectedActivityBecomesInvisibleOnlyAfterStopped() {
        val state = UsageActivityState()
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", 100L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", 200L)
        assertEquals(true, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video", 250L)

        applyLifecycle(state, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader", 300L)
        assertEquals(false, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
        assertFalse(state.visibleActivityKeys.contains("selected\u0000Reader"))
    }

    @Test
    fun noVisibleActivityRemainsUnknown() {
        assertNull(isSelectedAppVisible(emptySet(), setOf("selected")))
    }

    @Test
    fun olderStoppedDoesNotClearNewerResumedActivity() {
        val state = UsageActivityState()
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", 100L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", 200L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", 300L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader", 250L)

        assertTrue(state.resumedActivityKeys.contains("selected\u0000Reader"))
        assertEquals(true, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
    }

    @Test
    fun repeatedSplitScreenSwitchesDoNotLeaveSelectedAppVisibleAfterStopped() {
        val state = UsageActivityState()
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader", 100L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader", 200L)
        repeat(8) { index ->
            val other = "Video$index"
            applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", other, 300L + index * 2)
            assertEquals(true, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
            applyLifecycle(state, UsageEvents.Event.ACTIVITY_PAUSED, "other", other, 301L + index * 2)
        }
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_RESUMED, "other", "CurrentVideo", 500L)
        applyLifecycle(state, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader", 600L)

        assertEquals(false, isSelectedAppVisible(state.visibleActivityKeys, setOf("selected")))
    }
}
