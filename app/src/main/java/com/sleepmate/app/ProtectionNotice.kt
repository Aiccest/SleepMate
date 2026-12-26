package com.sleepmate.app

import android.content.Context

/**
 * User-visible protection notice derived from a protection event/state.
 * Kept as typed state; localized text is resolved only at the Android boundary.
 */
internal sealed class ProtectionNotice {
    data object WaitingForMonitoringConditions : ProtectionNotice()
    data object ForegroundStateRecovering : ProtectionNotice()
    enum class ForegroundUnknownReason { CHECK_USAGE_ACCESS, RETRYING, WAITING_FOR_UNLOCK, RECOVERING }
    data class ForegroundStateUnknown(val reason: ForegroundUnknownReason) : ProtectionNotice()
    data object TargetAppLeft : ProtectionNotice()
    data object AwaitingForegroundReentry : ProtectionNotice()
    data class TargetAppEntered(val intervalMinutes: Int) : ProtectionNotice()
    data object PhoneStill : ProtectionNotice()
    data class PhoneActive(val intervalMinutes: Int) : ProtectionNotice()
    data object OverlayPermissionRequired : ProtectionNotice()
    data class AwakeConfirmed(val intervalMinutes: Int) : ProtectionNotice()

    enum class RecoveryReason { SYSTEM_REJECTED_START, OPEN_APP_TO_RECOVER }
    data class RecoveryRequired(val reason: RecoveryReason) : ProtectionNotice()
}

/** The single mapping from typed protection notices to localized notification text. */
internal object ProtectionNoticeText {
    fun render(context: Context, notice: ProtectionNotice): String = when (notice) {
        ProtectionNotice.WaitingForMonitoringConditions -> context.getString(R.string.notice_waiting_conditions)
        ProtectionNotice.ForegroundStateRecovering -> context.getString(R.string.notice_foreground_recovering)
        is ProtectionNotice.ForegroundStateUnknown -> when (notice.reason) {
            ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS -> context.getString(R.string.notice_unknown_check_usage)
            ProtectionNotice.ForegroundUnknownReason.RETRYING -> context.getString(R.string.notice_unknown_retrying)
            ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK -> context.getString(R.string.notice_unknown_waiting_unlock)
            ProtectionNotice.ForegroundUnknownReason.RECOVERING -> context.getString(R.string.notice_foreground_recovering)
        }
        ProtectionNotice.TargetAppLeft -> context.getString(R.string.notice_target_left)
        ProtectionNotice.AwaitingForegroundReentry -> context.getString(R.string.notice_awaiting_reentry)
        is ProtectionNotice.TargetAppEntered -> context.getString(R.string.notice_target_entered, notice.intervalMinutes)
        ProtectionNotice.PhoneStill -> context.getString(R.string.notice_phone_still)
        is ProtectionNotice.PhoneActive -> context.getString(R.string.notice_phone_active, notice.intervalMinutes)
        ProtectionNotice.OverlayPermissionRequired -> context.getString(R.string.notice_overlay_permission)
        is ProtectionNotice.AwakeConfirmed -> context.getString(R.string.notice_awake_confirmed, notice.intervalMinutes)
        is ProtectionNotice.RecoveryRequired -> when (notice.reason) {
            ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START -> context.getString(R.string.notice_recovery_system_rejected)
            ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER -> context.getString(R.string.notice_recovery_open_app)
        }
    }
}
