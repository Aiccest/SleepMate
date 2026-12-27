package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionNoticeTextTest {
    @Test
    fun rendersFixedProtectionMessages() {
        assertEquals("睡眠保护已启动，正在等待监测条件", ProtectionNoticeText.render(ProtectionNotice.WaitingForMonitoringConditions))
        assertEquals("已离开所选应用，睡眠检测已暂停", ProtectionNoticeText.render(ProtectionNotice.TargetAppLeft))
        assertEquals("睡眠处理后检测已暂停；等待所选应用状态明确变化", ProtectionNoticeText.render(ProtectionNotice.AwaitingForegroundReentry))
        assertEquals("手机已静止，等待连续静止约8秒", ProtectionNoticeText.render(ProtectionNotice.PhoneStill))
        assertEquals("需要允许显示在其他应用上层，才能显示睡眠确认提示", ProtectionNoticeText.render(ProtectionNotice.OverlayPermissionRequired))
    }

    @Test
    fun rendersIntervalMessagesFromTypedValues() {
        assertEquals("已进入所选应用；5分钟后启动静止检测", ProtectionNoticeText.render(ProtectionNotice.TargetAppEntered(5)))
        assertEquals("检测到手机活动；传感器已停止，10分钟后重新检测", ProtectionNoticeText.render(ProtectionNotice.PhoneActive(10)))
        assertEquals("已确认仍然清醒；3分钟后重新检测", ProtectionNoticeText.render(ProtectionNotice.AwakeConfirmed(3)))
    }

    @Test
    fun recoveryMessagesAreRestrictedToExplicitReasons() {
        assertEquals("等待系统允许恢复", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)))
        assertEquals("需要打开应用恢复", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)))
    }

    @Test
    fun foregroundUnknownReasonsHaveDistinctActionableNotices() {
        assertEquals(
            "正在恢复所选应用状态；确认前暂不启动检测",
            ProtectionNoticeText.render(ProtectionNotice.ForegroundStateRecovering)
        )
        assertEquals(
            "无法确认所选应用状态；请检查使用情况访问权限",
            ProtectionNoticeText.render(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.CHECK_USAGE_ACCESS))
        )
        assertEquals(
            "暂时无法确认所选应用状态；正在重试",
            ProtectionNoticeText.render(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.RETRYING))
        )
        assertEquals(
            "屏幕已锁定；解锁后重新确认所选应用状态",
            ProtectionNoticeText.render(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.WAITING_FOR_UNLOCK))
        )
        assertEquals(
            "正在恢复所选应用状态；确认前暂不启动检测",
            ProtectionNoticeText.render(ProtectionNotice.ForegroundStateUnknown(ProtectionNotice.ForegroundUnknownReason.RECOVERING))
        )
    }

}