package com.sleepmate.app

import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Presentation and filtering rules for both structured and legacy diagnostic records.
 *
 * New records are classified from stable metadata. Text heuristics are retained only
 * for pre-migration records and camera experiment entries not yet migrated to event IDs.
 */
internal object DiagnosticLogPresentation {
    private val structuredErrorEventIds = setOf(
        DiagnosticEventIds.FOREGROUND_MONITOR_FAILED,
        DiagnosticEventIds.USAGE_EVENTS_QUERY_RETURNED_NULL,
        DiagnosticEventIds.USAGE_EVENTS_QUERY_TIMED_OUT,
        DiagnosticEventIds.USAGE_EVENTS_QUERY_FAILED,
        DiagnosticEventIds.MOTION_SENSOR_LOOKUP_FAILED,
        DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE,
        DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_FAILED,
        DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID,
        DiagnosticEventIds.MOTION_SENSOR_SAMPLE_INVALID_RETRY_SCHEDULED,
        DiagnosticEventIds.MOTION_SENSOR_UNAVAILABLE_RETRY_SCHEDULED,
        DiagnosticEventIds.USAGE_EVENTS_QUERY_STILL_RUNNING,
        DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_PERMISSION_MISSING,
        DiagnosticEventIds.SLEEP_CONFIRMATION_OVERLAY_FAILED,
        DiagnosticEventIds.MEDIA_PAUSE_ATTEMPT_FAILED,
        DiagnosticEventIds.HOME_LAUNCH_FAILED,
        DiagnosticEventIds.DEVICE_LOCK_FAILED,
        DiagnosticEventIds.MEDIA_PAUSE_DISPATCH_FAILED,
        DiagnosticEventIds.BOOT_RESTORE_FAILED,
        DiagnosticEventIds.NOTIFICATION_UPDATE_FAILED,
        DiagnosticEventIds.SERVICE_FOREGROUND_PROMOTION_FAILED,
        DiagnosticEventIds.RECOVERY_NOTICE_FAILED,
        DiagnosticEventIds.SERVICE_TASK_REMOVAL_RECOVERY_FAILED,
        DiagnosticEventIds.PROTECTION_EXECUTION_UNHANDLED_FAILURE,
        DiagnosticEventIds.MAIN_ACTIVITY_OPERATION_FAILED,
        DiagnosticEventIds.SERVICE_OPERATION_FAILED
    )

    fun isEyeDiagnostic(record: DiagnosticLogRecord): Boolean {
        if (record.eventId != null) return record.category == "eyes"
        val line = record.rawMessage.orEmpty()
        return line.contains("确认睁眼比例") ||
            line.contains("本轮检测已确认清醒") ||
            line.contains("双眼同时达到睁眼标准") ||
            line.contains("双眼同时睁开") ||
            line.contains("双眼未同时达到睁眼标准") ||
            line.contains("技术性无效") ||
            line.contains("双眼睁开帧数") ||
            line.contains("awake confirmed in window") ||
            line.contains("openFrames=") ||
            line.contains("validEyeFrames=") ||
            line.contains("unknownEyeFrames=") ||
            line.contains("awakeRatio=") ||
            line.contains("awakePct=") ||
            line.contains("lastLeft=") ||
            line.contains("lastRight=") ||
            Regex("""\bclass=(?:OPEN|NOT_BOTH_OPEN|TECHNICAL_INVALID)\b""").containsMatchIn(line)
    }

    fun isError(record: DiagnosticLogRecord): Boolean {
        if (record.eventId != null) {
            val failedSensorRegistration =
                record.eventId == DiagnosticEventIds.MOTION_SENSOR_REGISTRATION_RESULT &&
                    record.arguments["registered"] == DiagnosticLogValue.BooleanValue(false)
            val failedSensorUnregistration =
                record.eventId == DiagnosticEventIds.MOTION_SENSOR_UNREGISTRATION_RESULT &&
                    record.arguments["unregister_succeeded"] == DiagnosticLogValue.BooleanValue(false)
            return record.eventId in structuredErrorEventIds ||
                failedSensorRegistration ||
                failedSensorUnregistration ||
                record.severity.equals("error", ignoreCase = true)
        }
        val line = record.rawMessage.orEmpty()
        val explicitFailure = listOf("异常", "失败", "错误", "无效", "不可用")
            .any { line.contains(it) }
        val failureCount = Regex("""(?:失败次数|失败数量)\s*[=:：]\s*(?:[1-9]\d*(?:\.\d+)?|是)""")
            .containsMatchIn(line)
        val errorValue = line.contains("错误：") || line.contains("错误=")
        val timeoutValue = line.contains("超时=") || line.contains("超时：")
        val technicalFailureMarker = Regex(
            """(?i)\b(?:[A-Za-z0-9_]*(?:Exception|Error)|exception|error\s*[:=]|failed|failure|invalid|unavailable|timed\s+out|timeout|OOM)\b"""
        ).containsMatchIn(line)
        return explicitFailure || failureCount || errorValue || timeoutValue || technicalFailureMarker
    }

    fun matchesCategory(record: DiagnosticLogRecord, category: String): Boolean {
        val eyeDiagnostic = isEyeDiagnostic(record)
        val error = isError(record)
        return when (category) {
            "runtime" -> !eyeDiagnostic && !error
            "eyes" -> eyeDiagnostic
            "errors" -> error
            else -> true
        }
    }

    fun timestampMs(record: DiagnosticLogRecord): Long? =
        record.timestampMs ?: parseLegacyTimestamp(record.rawMessage.orEmpty())

    fun displayText(context: android.content.Context, record: DiagnosticLogRecord): String {
        val message = record.rawMessage.orEmpty()
        if (record.eventId == null) return message

        val eventResourceId = context.resources.getIdentifier(
            "diag_event_${record.eventId}",
            "string",
            context.packageName
        )
        if (eventResourceId == 0) {
            return record.timestampMs?.let { "${formatTimestamp(it)}  $message" } ?: message
        }

        val title = context.getString(eventResourceId)
        val argumentLabels = record.arguments.keys.associateWith { key ->
            val resourceId = context.resources.getIdentifier(
                "diag_arg_$key",
                "string",
                context.packageName
            )
            if (resourceId == 0) key.replace('_', ' ') else context.getString(resourceId)
        }
        val localizedTextArgumentValues = record.arguments.mapNotNull { (key, value) ->
            (value as? DiagnosticLogValue.Text)?.let { textValue ->
                val resourceId = context.resources.getIdentifier(
                    "diag_value_${key}_${textValue.value.lowercase(Locale.ROOT)}",
                    "string",
                    context.packageName
                )
                if (resourceId == 0) null else (key to textValue.value) to context.getString(resourceId)
            }
        }.toMap()
        val argumentLines = formatArgumentLines(
            arguments = record.arguments,
            labels = argumentLabels,
            yesLabel = context.getString(R.string.diag_value_yes),
            noLabel = context.getString(R.string.diag_value_no),
            nullLabel = context.getString(R.string.diag_value_null),
            valueLabels = localizedTextArgumentValues
        )
        val body = buildList {
            add(title)
            if (argumentLines.isNotEmpty()) {
                add("${context.getString(R.string.diag_structured_arguments)}:\n  ${argumentLines.joinToString("\n  ")}")
            }
            if (message.isNotBlank()) {
                add("${context.getString(R.string.log_original_detail)}: $message")
            }
        }.joinToString("\n  ")
        return record.timestampMs?.let { "${formatTimestamp(it)}  $body" } ?: body
    }

    internal fun formatArgumentLines(
        arguments: Map<String, DiagnosticLogValue>,
        labels: Map<String, String>,
        yesLabel: String,
        noLabel: String,
        nullLabel: String,
        valueLabels: Map<Pair<String, String>, String> = emptyMap()
    ): List<String> = arguments.toSortedMap().map { (key, value) ->
        val label = labels[key] ?: key.replace('_', ' ')
        val renderedValue = when (value) {
            is DiagnosticLogValue.Text -> valueLabels[key to value.value] ?: value.value
            is DiagnosticLogValue.BooleanValue -> if (value.value) yesLabel else noLabel
            is DiagnosticLogValue.NumberValue -> value.value
            DiagnosticLogValue.NullValue -> nullLabel
        }
        "$label: $renderedValue"
    }

    private fun formatTimestamp(timestampMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
            .format(Date(timestampMs))

    fun filter(
        records: List<DiagnosticLogRecord>,
        category: String,
        cutoffMs: Long
    ): List<DiagnosticLogRecord> = records.filter { record ->
        matchesCategory(record, category) &&
            (cutoffMs == Long.MIN_VALUE || timestampMs(record)?.let { it >= cutoffMs } != false)
    }

    private fun parseLegacyTimestamp(line: String): Long? {
        val hasMillis = line.length >= 23 && line.getOrNull(19) == '.'
        val length = if (hasMillis) 23 else 19
        val pattern = if (hasMillis) "yyyy-MM-dd HH:mm:ss.SSS" else "yyyy-MM-dd HH:mm:ss"
        if (line.length < length) return null
        return try {
            val position = ParsePosition(0)
            val parsed = SimpleDateFormat(pattern, Locale.getDefault()).apply {
                isLenient = false
            }.parse(line.substring(0, length), position)
            parsed?.time?.takeIf { position.index == length }
        } catch (_: Exception) {
            null
        }
    }
}
