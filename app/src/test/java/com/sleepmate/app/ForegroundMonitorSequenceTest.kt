package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundMonitorSequenceTest {
    private data class PublishedState(
        var known: Boolean = false,
        var selectedActive: Boolean = false,
        var notice: ProtectionNotice = ProtectionNotice.ForegroundStateRecovering
    )

    private fun applyDecision(state: PublishedState, decision: ForegroundMonitorDecision) {
        when (decision) {
            ForegroundMonitorDecision.UNKNOWN -> {
                state.known = false
                state.selectedActive = false
                state.notice = ProtectionNotice.ForegroundStateUnknown(
                    ProtectionNotice.ForegroundUnknownReason.RECOVERING
                )
            }
            ForegroundMonitorDecision.SELECTED_APP -> {
                if (shouldApplyTargetForegroundTransition(state.known, state.selectedActive, true)) {
                    state.known = true
                    state.selectedActive = true
                    state.notice = ProtectionNotice.TargetAppEntered(5)
                }
            }
            ForegroundMonitorDecision.OTHER_APP -> {
                if (shouldApplyTargetForegroundTransition(state.known, state.selectedActive, false)) {
                    state.known = true
                    state.selectedActive = false
                    state.notice = ProtectionNotice.TargetAppLeft
                }
            }
        }
    }

    private fun applyLifecycle(
        activityState: UsageActivityState,
        event: Int,
        packageName: String,
        activity: String
    ) {
        reduceUsageActivityState(
            activityState,
            event,
            packageName,
            activity,
            Build.VERSION_CODES.Q
        )
    }

    @Test
    fun repeatedSplitScreenSwitchesKeepPausedVisibleSelectedAppActiveUntilStopped() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(
            published,
            resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
        )
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        repeat(8) {
            // Losing RESUMED does not mean the selected split-screen window is hidden.
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
            val selectedStillVisible = resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
            assertEquals(ForegroundMonitorDecision.SELECTED_APP, selectedStillVisible)
            applyDecision(published, selectedStillVisible)
            assertTrue(published.known)
            assertTrue(published.selectedActive)
            assertEquals(
                "已进入所选应用；5分钟后启动静止检测",
                ProtectionNoticeText.render(published.notice)
            )

            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
            val stillSelected = resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
            assertEquals(ForegroundMonitorDecision.SELECTED_APP, stillSelected)
        }

        // A STOPPED event removes the selected window's visible evidence.
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        assertFalse(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            SelectedForegroundState.NO_VISIBLE_ACTIVITY,
            resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun selectedAppRemainsActiveWhenOtherAppsAreAlsoResumedInMultiWindow() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(
            published,
            resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
        )
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        // Android multi-resume keeps both split-screen and floating-window
        // activities RESUMED. The selected app remains eligible for monitoring.
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        val selectedStillActive = resolveForegroundMonitorDecision(
            resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
        )
        assertEquals(ForegroundMonitorDecision.SELECTED_APP, selectedStillActive)
        applyDecision(published, selectedStillActive)
        assertTrue(published.known)
        assertTrue(published.selectedActive)
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        val afterOtherPauses = resolveForegroundMonitorDecision(
            resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
        )
        assertEquals(ForegroundMonitorDecision.SELECTED_APP, afterOtherPauses)
        applyDecision(published, afterOtherPauses)
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)
    }

    @Test
    fun noVisibleActivityIsUnknownRatherThanAnAppLeftTransition() {
        val decision = resolveForegroundMonitorDecision(SelectedForegroundState.NO_VISIBLE_ACTIVITY)
        assertEquals(ForegroundMonitorDecision.UNKNOWN, decision)

        val published = PublishedState(known = true, selectedActive = true)
        applyDecision(published, decision)

        assertFalse(published.known)
        assertFalse(published.selectedActive)
        assertEquals(
            "睡眠保护已启动，正在等待监测条件",
            ProtectionNoticeText.render(published.notice)
        )
        assertFalse(shouldApplyTargetForegroundTransition(true, false, false))
    }

    @Test
    fun pausedSelectedPageRemainsActiveUntilItsStoppedEvent() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(
            published,
            resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
        )
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        assertTrue(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            SelectedForegroundState.SELECTED_APP,
            resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
        )
        applyDecision(
            published,
            resolveForegroundMonitorDecision(
                resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
            )
        )
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        val confirmedOther = resolveForegroundMonitorDecision(
            resolveSelectedForegroundState(activities.visibleActivityKeys, setOf("selected"))
        )
        assertEquals(ForegroundMonitorDecision.OTHER_APP, confirmedOther)
        applyDecision(published, confirmedOther)
        assertEquals(
            "已离开所选应用，睡眠检测已暂停",
            ProtectionNoticeText.render(published.notice)
        )
    }

    @Test
    fun repeatedSameForegroundStateDoesNotRepublishTransition() {
        assertTrue(shouldApplyTargetForegroundTransition(false, false, false))
        assertTrue(shouldApplyTargetForegroundTransition(true, false, true))
        assertTrue(shouldApplyTargetForegroundTransition(true, true, false))
        assertFalse(shouldApplyTargetForegroundTransition(true, true, true))
        assertFalse(shouldApplyTargetForegroundTransition(true, false, false))
    }

    @Test
    fun everyUsageEventsQueryFailureBecomesUnknownInsteadOfAppLeft() {
        val failures = listOf(
            UsageEventsQueryExecutor.Outcome.TimedOut,
            UsageEventsQueryExecutor.Outcome.Busy,
            UsageEventsQueryExecutor.Outcome.Failed(IllegalStateException("query failed")),
            UsageEventsQueryExecutor.Outcome.Closed
        )

        failures.forEach { outcome ->
            val notice = foregroundQueryFailureNotice(outcome)
            assertEquals(
                ProtectionNotice.ForegroundStateUnknown(
                    ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS
                ),
                notice
            )
            assertEquals(
                "睡眠保护已启动，正在等待监测条件",
                ProtectionNoticeText.render(notice!!)
            )
        }

        assertNull(foregroundQueryFailureNotice(UsageEventsQueryExecutor.Outcome.Success<List<UsageEventSnapshot>>(emptyList())))
    }
}
