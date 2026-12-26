package com.sleepmate.app

import android.content.Context
import androidx.annotation.StringRes

/** Typed protection state; localized text is resolved at the Android boundary. */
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

/** One pure mapping from typed notice states to Android string resources. */
internal object ProtectionNoticeText {
    @StringRes
    fun resourceId(notice: ProtectionNotice): Int = when (notice) {
        ProtectionNotice.WaitingForMonitoringConditions -> R.string.notice_waiting_conditions
        ProtectionNotice.ForegroundStateRecovering -> R.string.notice_foreground_recovering
        is ProtectionNotice.ForegroundStateUnknown -> when (notice.reason) {
            ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS -> R.string.notice_unknown_check_usage
            ProtectionNotice.ForegroundUnknownReason.RETRYING -> R.string.notice_unknown_retrying
            ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK -> R.string.notice_unknown_waiting_unlock
            ProtectionNotice.ForegroundUnknownReason.RECOVERING -> R.string.notice_foreground_recovering
        }
        ProtectionNotice.TargetAppLeft -> R.string.notice_target_left
        ProtectionNotice.AwaitingForegroundReentry -> R.string.notice_awaiting_reentry
        is ProtectionNotice.TargetAppEntered -> R.string.notice_target_entered
        ProtectionNotice.PhoneStill -> R.string.notice_phone_still
        is ProtectionNotice.PhoneActive -> R.string.notice_phone_active
        ProtectionNotice.OverlayPermissionRequired -> R.string.notice_overlay_permission
        is ProtectionNotice.AwakeConfirmed -> R.string.notice_awake_confirmed
        is ProtectionNotice.RecoveryRequired -> when (notice.reason) {
            ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START -> R.string.notice_recovery_system_rejected
            ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER -> R.string.notice_recovery_open_app
        }
    }

    fun formatArgs(notice: ProtectionNotice): Array<Any> = when (notice) {
        is ProtectionNotice.TargetAppEntered -> arrayOf(notice.intervalMinutes)
        is ProtectionNotice.PhoneActive -> arrayOf(notice.intervalMinutes)
        is ProtectionNotice.AwakeConfirmed -> arrayOf(notice.intervalMinutes)
        else -> emptyArray()
    }

    fun render(context: Context, notice: ProtectionNotice): String =
        context.getString(resourceId(notice), *formatArgs(notice))
}
