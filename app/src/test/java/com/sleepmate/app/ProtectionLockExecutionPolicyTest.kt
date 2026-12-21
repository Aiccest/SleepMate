package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionLockExecutionPolicyTest {
    @Test
    fun lockRequiresActiveProtectionAndDeviceAdmin() {
        assertTrue(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                adminActive = true
            )
        )
    }

    @Test
    fun canceledProtectionJobCannotRunProtectionActions() {
        assertFalse(shouldExecuteProtectionAction(protectionJobActive = false))
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = false,
                adminActive = true
            )
        )
    }

    @Test
    fun explicitStopBlocksActionsEvenWhenPreferenceRollbackLeavesEnabled() {
        assertFalse(
            shouldExecuteProtectionAction(
                protectionJobActive = true,
                stopPending = true
            )
        )
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                adminActive = true,
                stopPending = true
            )
        )
    }

    @Test
    fun revokedDeviceAdminCannotLock() {
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                adminActive = false
            )
        )
    }
}
