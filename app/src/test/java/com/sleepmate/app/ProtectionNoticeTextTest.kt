package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtectionNoticeTextTest {
    @Test
    fun normalMonitoringStatesShareThePersistentNotice() {
        val expected = "你负责睡觉，我负责盯梢 👀"
        assertEquals(expected, ProtectionNoticeText.render(ProtectionNotice.WaitingForMonitoringConditions))
        assertEquals(expected, ProtectionNoticeText.render(ProtectionNotice.ScreenSessionStarted(5)))
        assertEquals(expected, ProtectionNoticeText.render(ProtectionNotice.PhoneStill))
        assertEquals(expected, ProtectionNoticeText.render(ProtectionNotice.PhoneActive(10)))
        assertEquals(expected, ProtectionNoticeText.render(ProtectionNotice.AwakeConfirmed(3)))
    }

    @Test
    fun actionableStatesUseShortMessages() {
        assertEquals("需要悬浮窗权限", ProtectionNoticeText.render(ProtectionNotice.OverlayPermissionRequired))
        assertEquals("已确认睡眠，正在保护", ProtectionNoticeText.render(ProtectionNotice.SleepConfirmed))
        assertEquals("系统暂未允许启动", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.SYSTEM_REJECTED_START)))
        assertEquals("请打开应用恢复", ProtectionNoticeText.render(ProtectionNotice.RecoveryRequired(ProtectionNotice.RecoveryReason.OPEN_APP_TO_RECOVER)))
    }
}
