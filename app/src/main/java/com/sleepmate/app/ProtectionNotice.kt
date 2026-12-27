package com.sleepmate.app

/**
 * User-visible protection notice derived from a protection event/state.
 * Kept free of Android dependencies so its text mapping is JVM-testable.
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

    enum class RecoveryReason(val message: String) {
        SYSTEM_REJECTED_START("等待系统允许恢复"),
        OPEN_APP_TO_RECOVER("需要打开应用恢复")
    }

    data class RecoveryRequired(val reason: RecoveryReason) : ProtectionNotice()
}

/** The single mapping from typed protection notices to notification text. */
internal object ProtectionNoticeText {
    fun render(notice: ProtectionNotice): String = when (notice) {
        ProtectionNotice.WaitingForMonitoringConditions -> "睡眠保护已启动，正在等待监测条件"
        ProtectionNotice.ForegroundStateRecovering -> "正在恢复所选应用状态；确认前暂不启动检测"
        is ProtectionNotice.ForegroundStateUnknown -> when (notice.reason) {
            ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS ->
                "无法确认所选应用状态；请检查使用情况访问权限"
            ProtectionNotice.ForegroundUnknownReason.RETRYING ->
                "暂时无法确认所选应用状态；正在重试"
            ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK ->
                "屏幕已锁定；解锁后重新确认所选应用状态"
            ProtectionNotice.ForegroundUnknownReason.RECOVERING ->
                "正在恢复所选应用状态；确认前暂不启动检测"
        }
        ProtectionNotice.TargetAppLeft -> "已离开所选应用，睡眠检测已暂停"
        ProtectionNotice.AwaitingForegroundReentry -> "睡眠处理后检测已暂停；等待所选应用状态明确变化"
        is ProtectionNotice.TargetAppEntered -> "已进入所选应用；${notice.intervalMinutes}分钟后启动静止检测"
        ProtectionNotice.PhoneStill -> "手机已静止，等待连续静止约8秒"
        is ProtectionNotice.PhoneActive -> "检测到手机活动；传感器已停止，${notice.intervalMinutes}分钟后重新检测"
        ProtectionNotice.OverlayPermissionRequired -> "需要允许显示在其他应用上层，才能显示睡眠确认提示"
        is ProtectionNotice.AwakeConfirmed -> "已确认仍然清醒；${notice.intervalMinutes}分钟后重新检测"
        is ProtectionNotice.RecoveryRequired -> notice.reason.message
    }
}