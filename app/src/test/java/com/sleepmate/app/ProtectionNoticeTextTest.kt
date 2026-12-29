package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionNoticeTextTest {
    @Test
    fun rendersFixedProtectionMessages() {
        assertEquals("睡眠保护已启动，正在等待监测条件", ProtectionNoticeText.render(ProtectionNotice.WaitingForMonitoringConditions))
        assertEquals("手机已静止，等待连续静止约8秒", ProtectionNoticeText.render(ProtectionNotice.PhoneStill))
        assertEquals("需要允许显示在其他应用上层，才能显示睡眠确认提示", ProtectionNoticeText.render(ProtectionNotice.OverlayPermissionRequired))
    }

    @Test
    fun rendersIntervalMessagesFromTypedValues() {
        assertEquals("本次亮屏已开始计时；5分钟后启动静止检测", ProtectionNoticeText.render(ProtectionNotice.ScreenSessionStarted(5)))
        assertEquals("检测到手机活动；传感器已停止，10分钟后重新检测", ProtectionNoticeText.render(ProtectionNotice.PhoneActive(10)))
        assertEquals("已确认仍然清醒；3分钟后重新检测", ProtectionNoticeText.render(ProtectionNotice.AwakeConfirmed(3)))
    }

    @Test
    fun recoveryMessagesAreRestrictedToExplicitReasons() {
        assertEquals("等待系统允许恢复", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)))
        assertEquals("需要打开应用恢复", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)))
    }
}
