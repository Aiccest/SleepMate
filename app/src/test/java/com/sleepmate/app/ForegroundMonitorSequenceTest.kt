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
        var selectedActive: Boolean? = null,
        var notice: ProtectionNotice = ProtectionNotice.ForegroundStateRecovering
    )

    private fun selectedAppActive(
        activityState: UsageActivityState,
        selectedPackages: Set<String>
    ): Boolean? = resolveSelectedAppForegroundState(
        activityState.visibleActivityKeys,
        activityState.latestActivityKey,
        selectedPackages
    ).isSelectedAppActive()

    private fun applyDecision(state: PublishedState, selectedActive: Boolean?) {
        if (selectedActive == null) {
            state.selectedActive = null
            state.notice = ProtectionNotice.ForegroundStateUnknown(
                ProtectionNotice.ForegroundUnknownReason.RECOVERING
            )
        } else if (state.selectedActive != selectedActive) {
            val wasUnknown = state.selectedActive == null
            state.selectedActive = selectedActive
            if (wasUnknown && !selectedActive) return
            state.notice = if (selectedActive) {
                ProtectionNotice.TargetAppEntered(5)
            } else {
                ProtectionNotice.TargetAppLeft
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
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        repeat(8) { switch ->
            val otherActivity = "Video$switch"
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", otherActivity)
            val selectedStillVisible =
                selectedAppActive(activities, setOf("selected"))
            assertEquals(true, selectedStillVisible)
            applyDecision(published, selectedStillVisible)
            assertEquals(true, published.selectedActive)
            assertEquals(
                "已进入所选应用；5分钟后启动静止检测",
                ProtectionNoticeText.render(published.notice)
            )

            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", otherActivity)
            assertEquals(
                true,
                selectedAppActive(activities, setOf("selected"))
            )
        }

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        assertFalse(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            false,
            selectedAppActive(activities, setOf("selected"))
        )
    }

    @Test
    fun selectedAppRemainsActiveWhenOtherAppsAreAlsoResumedInMultiWindow() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        val selectedStillActive =
            selectedAppActive(activities, setOf("selected"))
        assertEquals(true, selectedStillActive)
        applyDecision(published, selectedStillActive)
        assertEquals(true, published.selectedActive)
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        val afterOtherPauses =
            selectedAppActive(activities, setOf("selected"))
        assertEquals(true, afterOtherPauses)
        applyDecision(published, afterOtherPauses)
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)
    }

    @Test
    fun initialVisibleNonTargetDoesNotPublishAnAppLeftTransition() {
        val published = PublishedState()

        applyDecision(published, false)

        assertEquals(false, published.selectedActive)
        assertEquals(
            "睡眠保护已启动，正在等待监测条件",
            ProtectionNoticeText.render(published.notice)
        )
    }

    @Test
    fun noVisibleActivityIsUnknownRatherThanAnAppLeftTransition() {
        val decision = selectedAppActive(UsageActivityState(), setOf("selected"))
        assertNull(decision)

        val published = PublishedState(selectedActive = true)
        applyDecision(published, decision)

        assertNull(published.selectedActive)
        assertEquals(
            "睡眠保护已启动，正在等待监测条件",
            ProtectionNoticeText.render(published.notice)
        )
        assertNull(published.selectedActive)
    }

    @Test
    fun pausedSelectedPageRemainsActiveUntilItsStoppedEvent() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        assertTrue(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            true,
            selectedAppActive(activities, setOf("selected"))
        )
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        assertEquals(
            "已进入所选应用；5分钟后启动静止检测",
            ProtectionNoticeText.render(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        val confirmedOther = selectedAppActive(activities, setOf("selected"))
        assertEquals(false, confirmedOther)
        applyDecision(published, confirmedOther)
        assertEquals(
            "已离开所选应用，睡眠检测已暂停",
            ProtectionNoticeText.render(published.notice)
        )
    }

    @Test
    fun repeatedSplitScreenFocusChangesDoNotKeepSelectedAppVisibleAfterStopped() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        assertFalse("selected\u0000Reader" in activities.pausedVisibleActivityKeys)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")

        val selectedVisible = selectedAppActive(activities, setOf("selected"))
        assertEquals(false, selectedVisible)
        applyDecision(published, selectedVisible)
        assertEquals(
            "已离开所选应用，睡眠检测已暂停",
            ProtectionNoticeText.render(published.notice)
        )
    }

    @Test
    fun repeatedSameForegroundStateDoesNotRepublishTransition() {
        val state = PublishedState(selectedActive = true, notice = ProtectionNotice.TargetAppEntered(5))
        val originalNotice = state.notice
        applyDecision(state, true)
        assertEquals(true, state.selectedActive)
        assertEquals(originalNotice, state.notice)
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

    @Test
    fun pausedSelectedActivityRemainsVisibleWhenItsStoppedEventIsMissing() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, selectedAppActive(activities, setOf("selected")))
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")

        // Simulate the selected Activity's STOPPED event being absent. Other
        // packages continue producing lifecycle events during later polling.
        repeat(20) { index ->
            val activity = "Other$index"
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", activity)
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", activity)
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "other", activity)

            assertTrue(
                "selected Activity disappeared at iteration $index",
                "selected\u0000Reader" in activities.pausedVisibleActivityKeys
            )
            assertEquals(true, selectedAppActive(activities, setOf("selected")))
            applyDecision(published, selectedAppActive(activities, setOf("selected")))
            assertEquals(true, published.selectedActive)
            assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)
        }
    }

    @Test
    fun unlockReconciliationRequiresAnActiveUncommittedProtectionSession() {
        assertTrue(shouldReconcileForegroundAfterUnlock(true, true, true, false, false))
        assertFalse(shouldReconcileForegroundAfterUnlock(false, true, true, false, false))
        assertFalse(shouldReconcileForegroundAfterUnlock(true, false, true, false, false))
        assertFalse(shouldReconcileForegroundAfterUnlock(true, true, false, false, false))
        assertFalse(shouldReconcileForegroundAfterUnlock(true, true, true, true, false))
        assertFalse(shouldReconcileForegroundAfterUnlock(true, true, true, false, true))
    }

    @Test
    fun unlockRefreshPreservesVisibleSelectedActivityUntilItsStoppedEvent() {
        val activities = UsageActivityState()
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")

        // Unlock marks the foreground result unknown while retaining the
        // UsageEvents timeline for the fresh incremental query.
        assertEquals(true, selectedAppActive(activities, setOf("selected")))

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        assertEquals(true, selectedAppActive(activities, setOf("selected")))

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        assertEquals(false, selectedAppActive(activities, setOf("selected")))
    }


    @Test
    fun unlockRecoveryInvalidatesThenMarksUnknownThenReconciles() {
        val calls = mutableListOf<String>()

        reconcileForegroundAfterUnlock(
            eligible = true,
            invalidateInFlightRefresh = { calls += "invalidate" },
            markForegroundUnknown = { calls += "unknown" },
            refreshForeground = { calls += "reconcile" }
        )

        assertEquals(listOf("invalidate", "unknown", "reconcile"), calls)
    }

    @Test
    fun unlockRecoveryDoesNothingWhenSessionIsNotEligible() {
        val calls = mutableListOf<String>()

        reconcileForegroundAfterUnlock(
            eligible = false,
            invalidateInFlightRefresh = { calls += "invalidate" },
            markForegroundUnknown = { calls += "unknown" },
            refreshForeground = { calls += "reconcile" }
        )

        assertTrue(calls.isEmpty())
    }


}
