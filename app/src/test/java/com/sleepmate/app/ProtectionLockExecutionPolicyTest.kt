package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectionLockExecutionPolicyTest {
    @Test
    fun confirmedSleepContinuesWhileJobIsActiveAndNoExplicitStopIsPending() {
        assertTrue(
            shouldContinueProtectionExecution(
                protectionJobActive = true,
                stopPending = false
            )
        )
    }

    @Test
    fun canceledProtectionJobStopsExecution() {
        assertFalse(
            shouldContinueProtectionExecution(
                protectionJobActive = false,
                stopPending = false
            )
        )
    }

    @Test
    fun explicitStopStopsExecution() {
        assertFalse(
            shouldContinueProtectionExecution(
                protectionJobActive = true,
                stopPending = true
            )
        )
    }

    @Test
    fun deviceAdminLockRequiresOnlyActiveExecutionNoStopAndAdminPermission() {
        assertTrue(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                stopPending = false,
                adminActive = true
            )
        )
    }

    @Test
    fun deviceAdminPermissionIsRequiredForLock() {
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                stopPending = false,
                adminActive = false
            )
        )
    }

    @Test
    fun explicitStopBlocksFinalDeviceAdminLock() {
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = true,
                stopPending = true,
                adminActive = true
            )
        )
    }

    @Test
    fun canceledJobBlocksFinalDeviceAdminLock() {
        assertFalse(
            shouldExecuteDeviceAdminLock(
                protectionJobActive = false,
                stopPending = false,
                adminActive = true
            )
        )
    }

    @Test
    fun sleepCompletionHoldIsReleasedOnlyWhenSelectedAppIsActuallyForeground() {
        assertTrue(
            shouldReleaseSleepCompletionHold(
                awaitingForegroundReentry = true,
                selectedForegroundState = SelectedAppForegroundState.FOREGROUND
            )
        )
        assertFalse(
            shouldReleaseSleepCompletionHold(
                awaitingForegroundReentry = true,
                selectedForegroundState = SelectedAppForegroundState.VISIBLE_NOT_FOREGROUND
            )
        )
        assertFalse(
            shouldReleaseSleepCompletionHold(
                awaitingForegroundReentry = true,
                selectedForegroundState = SelectedAppForegroundState.NOT_VISIBLE
            )
        )
        assertFalse(
            shouldReleaseSleepCompletionHold(
                awaitingForegroundReentry = false,
                selectedForegroundState = SelectedAppForegroundState.FOREGROUND
            )
        )
    }
}
