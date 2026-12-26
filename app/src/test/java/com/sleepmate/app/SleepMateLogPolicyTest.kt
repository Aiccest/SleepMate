package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Test

class SleepMateLogPolicyTest {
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
