package com.sleepmate.app

/**
 * User-visible protection notice derived from a protection event/state.
 * Kept free of Android dependencies so its text mapping is JVM-testable.
 */
internal sealed class ProtectionNotice {
    data object WaitingForMonitoringConditions : ProtectionNotice()
    data class ScreenSessionStarted(val intervalMinutes: Int) : ProtectionNotice()
    data object PhoneStill : ProtectionNotice()
    data class PhoneActive(val intervalMinutes: Int) : ProtectionNotice()
    data object OverlayPermissionRequired : ProtectionNotice()
    data object SleepConfirmed : ProtectionNotice()
    data class AwakeConfirmed(val intervalMinutes: Int) : ProtectionNotice()

    enum class RecoveryReason(val message: String) {
        SYSTEM_REJECTED_START("系统暂未允许启动"),
        OPEN_APP_TO_RECOVER("请打开应用恢复")
    }

    data class RecoveryRequired(val reason: RecoveryReason) : ProtectionNotice()
}

/**
 * Normal monitoring phases share one persistent-notification message.
 * Only actionable permission/recovery states replace it with a specific prompt.
 */
internal object ProtectionNoticeText {
    private const val PROTECTION_MESSAGE = "你负责睡觉，我负责盯梢 👀"

    fun render(notice: ProtectionNotice): String = when (notice) {
        ProtectionNotice.WaitingForMonitoringConditions -> PROTECTION_MESSAGE
        is ProtectionNotice.ScreenSessionStarted -> PROTECTION_MESSAGE
        ProtectionNotice.PhoneStill -> PROTECTION_MESSAGE
        is ProtectionNotice.PhoneActive -> PROTECTION_MESSAGE
        ProtectionNotice.OverlayPermissionRequired -> "需要悬浮窗权限"
        ProtectionNotice.SleepConfirmed -> "已确认睡眠，正在保护"
        is ProtectionNotice.AwakeConfirmed -> PROTECTION_MESSAGE
        is ProtectionNotice.RecoveryRequired -> notice.reason.message
    }
}
