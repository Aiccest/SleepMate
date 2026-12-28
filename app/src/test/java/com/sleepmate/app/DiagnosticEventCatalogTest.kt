package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticEventCatalogTest {
    @Test
    fun eventIdsAreUniqueAndNonBlank() {
        val ids = DiagnosticEventCatalog.definitions.map { it.id }
        assertTrue(ids.isNotEmpty())
        assertTrue(ids.all { it.isNotBlank() })
        assertEquals(ids.size, ids.toSet().size)
        assertEquals(ids.size, DiagnosticEventCatalog.byId.size)
    }

    @Test
    fun everyEventUsesAKnownCategory() {
        val categories = setOf(
            DiagnosticEventCategories.FOREGROUND_MONITOR,
            DiagnosticEventCategories.SCREEN_STATE,
            DiagnosticEventCategories.LIFECYCLE,
            DiagnosticEventCategories.FOREGROUND_QUERY,
            DiagnosticEventCategories.FOREGROUND_STATE,
            DiagnosticEventCategories.MOTION_SENSOR,
            DiagnosticEventCategories.DETECTION_SCHEDULE,
            DiagnosticEventCategories.SLEEP_CONFIRMATION,
            DiagnosticEventCategories.PROTECTION_EXECUTION,
            DiagnosticEventCategories.NOTIFICATION,
            DiagnosticEventCategories.CAMERA_EXPERIMENT
        )
        assertTrue(DiagnosticEventCatalog.definitions.all { it.category in categories })
    }

    @Test
    fun emittedServiceAndForegroundEventsAreRegistered() {
        val expected = setOf(
            DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_REISSUED,
            DiagnosticEventIds.SERVICE_START_RECOVERY_REQUEST_FAILED,
            DiagnosticEventIds.SERVICE_START_COMMAND_COMPLETED,
            DiagnosticEventIds.FOREGROUND_MONITOR_RECONCILIATION,
            DiagnosticEventIds.SELECTED_APP_CONFIGURATION_READ_FAILED,
            DiagnosticEventIds.USAGE_EVENTS_CLOCK_ROLLBACK,
            DiagnosticEventIds.USAGE_EVENTS_DUPLICATE_SKIPPED,
            DiagnosticEventIds.EXPERIMENT_CAMERA_TASK_CANCELLED,
            DiagnosticEventIds.EXPERIMENT_CAMERA_WINDOW_FAILED_RETRY,
            DiagnosticEventIds.EXPERIMENT_CAMERA_RECOGNITION_STOPPED,
            DiagnosticEventIds.EXPERIMENT_CAMERA_OPERATION_FAILED,
            DiagnosticEventIds.CAMERA_WINDOW_OPENING,
            DiagnosticEventIds.CAMERA_PERMISSION_CONFIRMED,
            DiagnosticEventIds.CAMERA_PROVIDER_WAITING,
            DiagnosticEventIds.CAMERA_PROVIDER_READY,
            DiagnosticEventIds.CAMERA_BINDING_FRONT_CAMERA,
            DiagnosticEventIds.CAMERA_STARTUP_TIMING,
            DiagnosticEventIds.CAMERA_ANALYSIS_ENDED,
            DiagnosticEventIds.EXPERIMENT_CAMERA_SESSION_ENDED,
            DiagnosticEventIds.CAMERA_WINDOW_CANCELLED,
            DiagnosticEventIds.CAMERA_ORIENTATION_RESET_REOPENED,
            DiagnosticEventIds.CAMERA_ROTATION_UPDATED,
            DiagnosticEventIds.CAMERA_DISPLAY_ROTATION_UPDATE_SKIPPED,
            DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_ENABLED,
            DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_LISTENER_UNAVAILABLE,
            DiagnosticEventIds.CAMERA_WINDOW_INVALIDATED_ORIENTATION_RESET,
            DiagnosticEventIds.CAMERA_PHYSICAL_ORIENTATION_UPDATE_SKIPPED,
            DiagnosticEventIds.CAMERA_EXPERIMENT_BOUND,
            DiagnosticEventIds.CAMERA_MLKIT_DETECTOR_CONFIG,
            DiagnosticEventIds.CAMERA_EXPOSURE_WINDOW_SUMMARY,
            DiagnosticEventIds.CAMERA_EXPOSURE_DIAGNOSTIC
        )
        assertTrue(DiagnosticEventCatalog.byId.keys.containsAll(expected))
    }
}
