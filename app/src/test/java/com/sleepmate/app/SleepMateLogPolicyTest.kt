package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepMateLogPolicyTest {
    @Test
    fun experimentCriticalLogsAreAllowedWithoutFormalProtection() {
        assertTrue(SleepMateLog.shouldAppendExperimentCriticalLog(
            loggingEnabled = true,
            keyLogsEnabled = true
        ))
    }

    @Test
    fun experimentCriticalLogsRespectDiagnosticAndKeyLogSwitches() {
        assertFalse(SleepMateLog.shouldAppendExperimentCriticalLog(
            loggingEnabled = false,
            keyLogsEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendExperimentCriticalLog(
            loggingEnabled = true,
            keyLogsEnabled = false
        ))
    }

    @Test
    fun experimentVerboseLogsAreAllowedWithoutFormalProtectionOnlyWhenEnabled() {
        assertTrue(SleepMateLog.shouldAppendExperimentCameraVerboseLog(
            loggingEnabled = true,
            cameraVerboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendExperimentCameraVerboseLog(
            loggingEnabled = false,
            cameraVerboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendExperimentCameraVerboseLog(
            loggingEnabled = true,
            cameraVerboseEnabled = false
        ))
    }

    @Test
    fun formalCriticalAndVerboseLogsStillRequireProtection() {
        assertFalse(SleepMateLog.shouldAppendProtectionCriticalLog(
            protectionEnabled = false,
            loggingEnabled = true,
            keyLogsEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionVerboseLog(
            protectionEnabled = false,
            loggingEnabled = true,
            verboseEnabled = true
        ))
    }

    @Test
    fun formalCameraVerboseLogsUseTheirOwnSwitchIndependentlyOfRuntimeVerboseSwitch() {
        assertTrue(SleepMateLog.shouldAppendProtectionCameraVerboseLog(
            protectionEnabled = true,
            loggingEnabled = true,
            cameraVerboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionCameraVerboseLog(
            protectionEnabled = false,
            loggingEnabled = true,
            cameraVerboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionCameraVerboseLog(
            protectionEnabled = true,
            loggingEnabled = false,
            cameraVerboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionCameraVerboseLog(
            protectionEnabled = true,
            loggingEnabled = true,
            cameraVerboseEnabled = false
        ))
    }

    @Test
    fun formalLogsStillRespectTheirDiagnosticSwitches() {
        assertFalse(SleepMateLog.shouldAppendProtectionCriticalLog(
            protectionEnabled = true,
            loggingEnabled = false,
            keyLogsEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionCriticalLog(
            protectionEnabled = true,
            loggingEnabled = true,
            keyLogsEnabled = false
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionVerboseLog(
            protectionEnabled = true,
            loggingEnabled = false,
            verboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendProtectionVerboseLog(
            protectionEnabled = true,
            loggingEnabled = true,
            verboseEnabled = false
        ))
    }
}
