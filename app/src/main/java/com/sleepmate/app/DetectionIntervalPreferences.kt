package com.sleepmate.app

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stores the user's fixed interval for the initial wait and every normal recheck.
 */
object DetectionIntervalPreferences {
    private const val PREFS_NAME = "sleepmate_detection_preferences"
    private const val KEY_INTERVAL_MINUTES = "interval_minutes"
    const val DEFAULT_INTERVAL_MINUTES = 15

    private val readFailureLogged = AtomicBoolean(false)

    fun getMinutes(context: Context): Int {
        return try {
            val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_INTERVAL_MINUTES, DEFAULT_INTERVAL_MINUTES)
            readFailureLogged.set(false)
            normalizeMinutes(stored)
        } catch (error: Exception) {
            if (readFailureLogged.compareAndSet(false, true)) {
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_read", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: ""), "fallback_minutes" to DEFAULT_INTERVAL_MINUTES))
            }
            DEFAULT_INTERVAL_MINUTES
        }
    }

    fun saveMinutes(context: Context, minutes: Int): Boolean {
        val preferences = try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_preferences_open", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            return false
        }
        val hadStoredValue = try {
            preferences.contains(KEY_INTERVAL_MINUTES)
        } catch (error: Exception) {
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_preference_inspect", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            return false
        }
        val previousValue = try {
            preferences.getInt(KEY_INTERVAL_MINUTES, DEFAULT_INTERVAL_MINUTES)
        } catch (error: Exception) {
            // A corrupt/wrong-typed stored value should not prevent the user
            // from replacing it with a valid interval.
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_previous_value_invalid", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            DEFAULT_INTERVAL_MINUTES
        }

        fun restorePreviousValue() {
            try {
                val rollback = preferences.edit()
                if (hadStoredValue) rollback.putInt(KEY_INTERVAL_MINUTES, previousValue)
                else rollback.remove(KEY_INTERVAL_MINUTES)
                rollback.apply()
            } catch (_: Exception) {
                // Preserve the original persistence failure.
            }
        }

        return try {
            val normalized = normalizeMinutes(minutes)
            val committed = preferences.edit()
                .putInt(KEY_INTERVAL_MINUTES, normalized)
                .commit()
            if (committed) true else {
                restorePreviousValue()
                SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_preference_commit"))
                false
            }
        } catch (error: Exception) {
            restorePreviousValue()
            SleepMateLog.addStructuredCritical(context, eventId = DiagnosticEventIds.SERVICE_OPERATION_FAILED, category = DiagnosticEventCategories.LIFECYCLE, message = "", arguments = mapOf("operation" to "detection_interval_preference_save", "exception_class" to error.javaClass.simpleName, "exception_message" to (error.message ?: "")))
            false
        }
    }

    fun getIntervalMs(context: Context): Long = getMinutes(context) * 60_000L

    /** Normalize even corrupted/extreme stored integers without Int subtraction overflow. */
    internal fun normalizeMinutes(minutes: Int): Int =
        ALLOWED_INTERVALS.minByOrNull {
            kotlin.math.abs(it.toLong() - minutes.toLong())
        } ?: DEFAULT_INTERVAL_MINUTES

    private val ALLOWED_INTERVALS = listOf(5, 10, 15, 20, 25, 30)
}
