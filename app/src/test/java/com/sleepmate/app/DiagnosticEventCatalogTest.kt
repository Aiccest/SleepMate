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
            DiagnosticEventCategories.NOTIFICATION
        )
        assertTrue(DiagnosticEventCatalog.definitions.all { it.category in categories })
    }
}
