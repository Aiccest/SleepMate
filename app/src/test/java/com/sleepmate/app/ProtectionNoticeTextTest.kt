package com.sleepmate.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionNoticeTextTest {
    @Test
    fun mapsFixedNoticesToLocalizedResources() {
        assertEquals(R.string.notice_waiting_conditions, ProtectionNoticeText.resourceId(ProtectionNotice.WaitingForMonitoringConditions))
        assertEquals(R.string.notice_target_left, ProtectionNoticeText.resourceId(ProtectionNotice.TargetAppLeft))
        assertEquals(R.string.notice_awaiting_reentry, ProtectionNoticeText.resourceId(ProtectionNotice.AwaitingForegroundReentry))
        assertEquals(R.string.notice_phone_still, ProtectionNoticeText.resourceId(ProtectionNotice.PhoneStill))
        assertEquals(R.string.notice_overlay_permission, ProtectionNoticeText.resourceId(ProtectionNotice.OverlayPermissionRequired))
    }

    @Test
    fun intervalNoticesKeepTheirTypedFormatArguments() {
        val entered = ProtectionNotice.TargetAppEntered(5)
        assertEquals(R.string.notice_target_entered, ProtectionNoticeText.resourceId(entered))
        assertArrayEquals(arrayOf(5), ProtectionNoticeText.formatArgs(entered))

        val active = ProtectionNotice.PhoneActive(10)
        assertEquals(R.string.notice_phone_active, ProtectionNoticeText.resourceId(active))
        assertArrayEquals(arrayOf(10), ProtectionNoticeText.formatArgs(active))

        val awake = ProtectionNotice.AwakeConfirmed(3)
        assertEquals(R.string.notice_awake_confirmed, ProtectionNoticeText.resourceId(awake))
        assertArrayEquals(arrayOf(3), ProtectionNoticeText.formatArgs(awake))
    }

    @Test
    fun recoveryReasonsMapToDistinctResources() {
        assertEquals(R.string.notice_recovery_system_rejected, ProtectionNoticeText.resourceId(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)))
        assertEquals(R.string.notice_recovery_open_app, ProtectionNoticeText.resourceId(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)))
    }

    @Test
    fun foregroundUnknownReasonsHaveDistinctActionableResources() {
        assertEquals(R.string.notice_foreground_recovering, ProtectionNoticeText.resourceId(ProtectionNotice.ForegroundStateRecovering))
        assertEquals(R.string.notice_unknown_check_usage, ProtectionNoticeText.resourceId(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS)))
        assertEquals(R.string.notice_unknown_retrying, ProtectionNoticeText.resourceId(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.RETRYING)))
        assertEquals(R.string.notice_unknown_waiting_unlock, ProtectionNoticeText.resourceId(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK)))
        assertEquals(R.string.notice_foreground_recovering, ProtectionNoticeText.resourceId(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.RECOVERING)))
    }
}
