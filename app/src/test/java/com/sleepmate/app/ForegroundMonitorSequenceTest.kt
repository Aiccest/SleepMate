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

    private fun applyDecision(state: PublishedState, selectedActive: Boolean?) {
        if (selectedActive == null) {
            state.selectedActive = null
            state.notice = ProtectionNotice.ForegroundStateUnknown(
                ProtectionNotice.ForegroundUnknownReason.RECOVERING
            )
        } else if (state.selectedActive != selectedActive) {
            state.selectedActive = selectedActive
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
        applyDecision(published, isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected")))
        assertEquals(
            R.string.notice_target_entered,
            ProtectionNoticeText.resourceId(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        repeat(8) { switch ->
            val otherActivity = "Video$switch"
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", otherActivity)
            val selectedStillVisible =
                isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
            assertEquals(true, selectedStillVisible)
            applyDecision(published, selectedStillVisible)
            assertEquals(true, published.selectedActive)
            assertEquals(
                R.string.notice_target_entered,
                ProtectionNoticeText.resourceId(published.notice)
            )

            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", otherActivity)
            assertEquals(
                true,
                isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
            )
        }

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        assertFalse(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            false,
            isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        )
    }

    @Test
    fun selectedAppRemainsActiveWhenOtherAppsAreAlsoResumedInMultiWindow() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected")))
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        val selectedStillActive =
            isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        assertEquals(true, selectedStillActive)
        applyDecision(published, selectedStillActive)
        assertEquals(true, published.selectedActive)
        assertEquals(
            R.string.notice_target_entered,
            ProtectionNoticeText.resourceId(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        val afterOtherPauses =
            isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        assertEquals(true, afterOtherPauses)
        applyDecision(published, afterOtherPauses)
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)
    }

    @Test
    fun completedEmptyVisibleSnapshotConfirmsTheSelectedAppWasLeft() {
        val decision = isSelectedAppVisible(emptySet(), setOf("selected"))
        assertFalse(decision)

        val published = PublishedState(selectedActive = true)
        applyDecision(published, decision)

        assertEquals(false, published.selectedActive)
        assertEquals(
            R.string.notice_target_left,
            ProtectionNoticeText.resourceId(published.notice)
        )
    }

    @Test
    fun usageQueryFailureKeepsUnknownSeparateFromConfirmedAppLeft() {
        val notice = foregroundQueryFailureNotice(UsageEventsQueryExecutor.Outcome.TimedOut)
        assertEquals(
            ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.RETRYING),
            notice
        )
        assertEquals(
            R.string.notice_unknown_retrying,
            ProtectionNoticeText.resourceId(notice!!)
        )
    }

    @Test
    fun pausedSelectedPageRemainsActiveUntilItsStoppedEvent() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected")))
        assertEquals(ProtectionNotice.TargetAppEntered(5), published.notice)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        assertTrue(activities.visibleActivityKeys.contains("selected\u0000Reader"))
        assertEquals(
            true,
            isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        )
        applyDecision(published, isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected")))
        assertEquals(
            R.string.notice_target_entered,
            ProtectionNoticeText.resourceId(published.notice)
        )

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")
        val confirmedOther = isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        assertEquals(false, confirmedOther)
        applyDecision(published, confirmedOther)
        assertEquals(
            R.string.notice_target_left,
            ProtectionNoticeText.resourceId(published.notice)
        )
    }

    @Test
    fun repeatedSplitScreenFocusChangesDoNotKeepSelectedAppVisibleAfterStopped() {
        val activities = UsageActivityState()
        val published = PublishedState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyDecision(published, isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected")))
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        assertTrue("selected\u0000Reader" in activities.pausedVisibleActivityKeys)

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", "Video")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "selected", "Reader")

        val selectedVisible = isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
        assertEquals(false, selectedVisible)
        applyDecision(published, selectedVisible)
        assertEquals(
            R.string.notice_target_left,
            ProtectionNoticeText.resourceId(published.notice)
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
                    ProtectionNotice.ForegroundUnknownReason.RETRYING
                ),
                notice
            )
            assertEquals(
                R.string.notice_unknown_retrying,
                ProtectionNoticeText.resourceId(notice!!)
            )
        }

        assertNull(foregroundQueryFailureNotice(UsageEventsQueryExecutor.Outcome.Success<List<UsageEventSnapshot>>(emptyList())))
    }

    @Test
    fun pausedSelectedActivityRemainsVisibleWhenItsStoppedEventIsMissing() {
        val activities = UsageActivityState()

        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "selected", "Reader")
        applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", "Video")

        repeat(20) { index ->
            val activity = "Other$index"
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_RESUMED, "other", activity)
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_PAUSED, "other", activity)
            applyLifecycle(activities, UsageEvents.Event.ACTIVITY_STOPPED, "other", activity)

            assertTrue("selected\u0000Reader" in activities.visibleActivityKeys)
            assertEquals(
                true,
                isSelectedAppVisible(activities.visibleActivityKeys, setOf("selected"))
            )
        }
    }

}
