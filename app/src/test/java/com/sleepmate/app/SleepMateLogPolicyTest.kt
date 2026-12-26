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
        assertTrue(SleepMateLog.shouldAppendExperimentVerboseLog(
            loggingEnabled = true,
            verboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendExperimentVerboseLog(
            loggingEnabled = false,
            verboseEnabled = true
        ))
        assertFalse(SleepMateLog.shouldAppendExperimentVerboseLog(
            loggingEnabled = true,
            verboseEnabled = false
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
