package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticLogPresentationTest {
    @Test
    fun structuredRuntimeClassificationDoesNotDependOnMessageLanguage() {
        val record = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = DiagnosticEventIds.MOTION_DETECTED,
            category = DiagnosticEventCategories.MOTION_SENSOR,
            rawMessage = "任意语言的诊断正文"
        )
        assertTrue(DiagnosticLogPresentation.matchesCategory(record, "runtime"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "eyes"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "errors"))
    }

    @Test
    fun structuredFailuresAreClassifiedByStableEventId() {
        val record = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = DiagnosticEventIds.DEVICE_LOCK_FAILED,
            category = DiagnosticEventCategories.PROTECTION_EXECUTION,
            rawMessage = "localized message without failure keywords"
        )
        assertTrue(DiagnosticLogPresentation.matchesCategory(record, "errors"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "runtime"))
    }

    @Test
    fun structuredCameraEyeDiagnosticsUseEyeCategory() {
        val record = DiagnosticLogRecord(
            timestampMs = 1L,
            eventId = DiagnosticEventIds.CAMERA_EYE_DECISION_EVIDENCE,
            category = DiagnosticEventCategories.EYES,
            severity = "info",
            rawMessage = null
        )

        assertTrue(DiagnosticLogPresentation.matchesCategory(record, "eyes"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "runtime"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "errors"))
    }

    @Test
    fun cameraExperimentFailuresUseStructuredSeverity() {
        val record = DiagnosticLogRecord(
            timestampMs = 1L,
            eventId = DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED,
            category = DiagnosticEventCategories.CAMERA_EXPERIMENT,
            severity = "error",
            rawMessage = null
        )

        assertTrue(DiagnosticLogPresentation.matchesCategory(record, "errors"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(record, "runtime"))
    }

    @Test
    fun failedSensorRegistrationUsesTypedBooleanArgument() {
        val failed = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_RESULT,
            category = DiagnosticEventCategories.MOTION_SENSOR,
            arguments = mapOf("registered" to DiagnosticLogValue.BooleanValue(false)),
            rawMessage = "sensor registration result"
        )
        val succeeded = failed.copy(
            arguments = mapOf("registered" to DiagnosticLogValue.BooleanValue(true))
        )
        assertTrue(DiagnosticLogPresentation.matchesCategory(failed, "errors"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(succeeded, "errors"))
    }

    @Test
    fun legacyEyeAndErrorHeuristicsRemainAvailable() {
        val eye = DiagnosticLogRecordCodec.fromLegacyLine(
            "2026-12-27 21:00:00.000  awake confirmed in window openFrames=3"
        )
        val error = DiagnosticLogRecordCodec.fromLegacyLine(
            "2026-12-27 21:00:01.000  设备锁定失败：权限未启用"
        )
        assertTrue(DiagnosticLogPresentation.matchesCategory(eye, "eyes"))
        assertTrue(DiagnosticLogPresentation.matchesCategory(error, "errors"))
        assertFalse(DiagnosticLogPresentation.matchesCategory(eye, "runtime"))
    }

    @Test
    fun legacyTechnicalFailureMarkersRemainRecognized() {
        val record = DiagnosticLogRecordCodec.fromLegacyLine(
            "2026-12-27 21:00:02.000  error=IllegalStateException: sample"
        )
        assertTrue(DiagnosticLogPresentation.matchesCategory(record, "errors"))
    }

    @Test
    fun missingLegacyTimestampRemainsVisibleInBoundedTimeFilter() {
        val record = DiagnosticLogRecordCodec.fromLegacyLine("legacy diagnostic without timestamp")
        assertEquals(1, DiagnosticLogPresentation.filter(listOf(record), "all", 1L).size)
    }

    @Test
    fun structuredArgumentsUseLocalizedLabelsAndTypedValues() {
        val lines = DiagnosticLogPresentation.formatArgumentLines(
            arguments = mapOf(
                "registered" to DiagnosticLogValue.BooleanValue(false),
                "timeout_ms" to DiagnosticLogValue.NumberValue("5000"),
                "reason" to DiagnosticLogValue.Text("sensor_recovered"),
                "optional" to DiagnosticLogValue.NullValue
            ),
            labels = mapOf(
                "registered" to "Registered",
                "timeout_ms" to "Timeout",
                "reason" to "Reason",
                "optional" to "Optional"
            ),
            yesLabel = "Yes",
            noLabel = "No",
            nullLabel = "Null"
        )
        assertEquals(
            listOf(
                "Optional: Null",
                "Reason: sensor_recovered",
                "Registered: No",
                "Timeout: 5000"
            ),
            lines
        )
    }

    @Test
    fun structuredRecordRetainsOriginalDiagnosticPayload() {
        val record = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = DiagnosticEventIds.MOTION_DETECTED,
            category = DiagnosticEventCategories.MOTION_SENSOR,
            arguments = mapOf("sample_index" to DiagnosticLogValue.NumberValue("7")),
            rawMessage = "原始诊断正文：sample_index=7"
        )
        assertEquals("原始诊断正文：sample_index=7", record.rawMessage)
        assertEquals("7", (record.arguments["sample_index"] as DiagnosticLogValue.NumberValue).value)
    }

    @Test
    fun structuredOperationValuesCanBeLocalizedWithoutChangingStoredCodes() {
        val lines = DiagnosticLogPresentation.formatArgumentLines(
            arguments = mapOf(
                "operation" to DiagnosticLogValue.Text("selected_app_configuration_read"),
                "reason" to DiagnosticLogValue.Text("overlay_prompt_timeout"),
                "unknown_operation" to DiagnosticLogValue.Text("future_operation")
            ),
            labels = mapOf(
                "operation" to "Operation",
                "reason" to "Reason",
                "unknown_operation" to "Unknown operation"
            ),
            yesLabel = "Yes",
            noLabel = "No",
            nullLabel = "Null",
            valueLabels = mapOf(
                ("operation" to "selected_app_configuration_read") to "Read selected-app configuration",
                ("reason" to "overlay_prompt_timeout") to "Sleep-confirmation prompt timed out"
            )
        )
        assertEquals(
            listOf(
                "Operation: Read selected-app configuration",
                "Reason: Sleep-confirmation prompt timed out",
                "Unknown operation: future_operation"
            ),
            lines
        )
    }

    @Test
    fun structuredDiagnosticCodesCanBeLocalizedWhileDetailsRemainVerbatim() {
        val lines = DiagnosticLogPresentation.formatArgumentLines(
            arguments = mapOf(
                "context" to DiagnosticLogValue.Text("phone_activity"),
                "interval_minutes" to DiagnosticLogValue.NumberValue("15"),
                "reason" to DiagnosticLogValue.Text("no_visible_activity"),
                "detail" to DiagnosticLogValue.Text("com.example.browser")
            ),
            labels = mapOf(
                "context" to "Context",
                "interval_minutes" to "Interval (minutes)",
                "reason" to "Reason",
                "detail" to "Additional detail"
            ),
            yesLabel = "Yes",
            noLabel = "No",
            nullLabel = "Null",
            valueLabels = mapOf(
                ("context" to "phone_activity") to "Phone activity detected",
                ("reason" to "no_visible_activity") to "No visible Activity could be confirmed"
            )
        )
        assertEquals(
            listOf(
                "Additional detail: com.example.browser",
                "Context: Phone activity detected",
                "Interval (minutes): 15",
                "Reason: No visible Activity could be confirmed"
            ),
            lines
        )
    }
}
