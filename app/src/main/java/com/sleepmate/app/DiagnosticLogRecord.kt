package com.sleepmate.app

import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Versioned diagnostic record envelope.
 *
 * Legacy records keep their original text in [rawMessage]. New event fields are
 * optional during the migration so old records can be read without guessing
 * their category or severity.
 */
internal sealed class DiagnosticLogValue {
    data class Text(val value: String) : DiagnosticLogValue()
    data class BooleanValue(val value: Boolean) : DiagnosticLogValue()
    data class NumberValue(val value: String) : DiagnosticLogValue()
    object NullValue : DiagnosticLogValue()
}

internal fun toDiagnosticLogValue(value: Any?): DiagnosticLogValue = when (value) {
    null -> DiagnosticLogValue.NullValue
    is Boolean -> DiagnosticLogValue.BooleanValue(value)
    is Number -> DiagnosticLogValue.NumberValue(value.toString())
    is CharSequence -> DiagnosticLogValue.Text(value.toString())
    is Char -> DiagnosticLogValue.Text(value.toString())
    else -> DiagnosticLogValue.Text(value.toString())
}

internal data class DiagnosticLogRecord(
    val timestampMs: Long?,
    val eventId: String?,
    val category: String?,
    val severity: String = "info",
    val arguments: Map<String, DiagnosticLogValue> = emptyMap(),
    val rawMessage: String?,
    val persistenceId: String? = null
)

/**
 * A delimiter-safe, versioned codec that has no Android dependencies and can
 * therefore be covered by local JVM unit tests.
 *
 * Values are URL-encoded individually; delimiters in messages and arguments
 * cannot corrupt the record boundary. A malformed record is never partially
 * decoded.
 */
internal object DiagnosticLogRecordCodec {
    private const val PREFIX = "SMLOG2|"
    private const val UTF_8 = "UTF-8"

    fun encode(record: DiagnosticLogRecord): String {
        val fields = listOf(
            encodeNullable(record.timestampMs?.toString()),
            encodeNullable(record.eventId),
            encodeNullable(record.category),
            encodeNullable(record.severity),
            encodeArguments(record.arguments),
            encodeNullable(record.rawMessage),
            encodeNullable(record.persistenceId)
        )
        return PREFIX + fields.joinToString("|")
    }

    fun decode(encoded: String): DiagnosticLogRecord? {
        if (!encoded.startsWith(PREFIX)) return null
        return try {
            val fields = splitPreservingEmpty(encoded.substring(PREFIX.length), '|')
            if (fields.size != 7) return null

            val timestampValue = decodeNullable(fields[0])
            val timestamp = timestampValue?.toLongOrNull()
            if (timestampValue != null && timestamp == null) return null

            val severity = decodeNullable(fields[3]) ?: return null
            val arguments = decodeArguments(fields[4]) ?: return null

            DiagnosticLogRecord(
                timestampMs = timestamp,
                eventId = decodeNullable(fields[1]),
                category = decodeNullable(fields[2]),
                severity = severity,
                arguments = arguments,
                rawMessage = decodeNullable(fields[5]),
                persistenceId = decodeNullable(fields[6])
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Wrap an existing timestamp-prefixed log line without translating or
     * modifying its original text. Unknown timestamps remain null.
     */
    fun fromLegacyLine(line: String): DiagnosticLogRecord =
        DiagnosticLogRecord(
            timestampMs = parseTimestamp(line),
            eventId = null,
            category = null,
            severity = "info",
            rawMessage = line
        )

    fun encodeTimestampPrefixedLine(
        timestampPrefix: String,
        record: DiagnosticLogRecord
    ): String = "$timestampPrefix  ${encode(record)}"

    /**
     * Returns the original visible line for a valid timestamp-prefixed envelope.
     * Legacy lines and malformed envelopes return null so callers can preserve
     * their existing display behavior.
     */
    fun decodeTimestampPrefixedDisplayLine(line: String): String? {
        val payloadStart = structuredPayloadStart(line) ?: return null
        val decoded = decode(line.substring(payloadStart)) ?: return null
        val outerTimestamp = parseTimestamp(line) ?: return null
        if (decoded.timestampMs != null && decoded.timestampMs != outerTimestamp) return null
        val message = decoded.rawMessage ?: return null
        val timestampLength = if (line.getOrNull(19) == '.') 23 else 19
        return line.substring(0, timestampLength) + "  " + message
    }

    /**
     * Read either a bare SMLOG2 envelope, a timestamp-prefixed SMLOG2 envelope,
     * or an untouched legacy display line. The timestamp prefix is retained by
     * the existing log writer for chronological sorting and the 300-entry cap.
     */
    fun decodeOrLegacy(line: String): DiagnosticLogRecord {
        decode(line)?.let { return it }

        val outerTimestamp = parseTimestamp(line)
        val payloadStart = structuredPayloadStart(line) ?: return fromLegacyLine(line)
        val decoded = decode(line.substring(payloadStart)) ?: return fromLegacyLine(line)

        // The outer timestamp is what the existing log sorter sees. Reject a
        // mismatch rather than allowing display order and record time to diverge.
        if (decoded.timestampMs != null && decoded.timestampMs != outerTimestamp) {
            return fromLegacyLine(line)
        }
        return decoded.copy(timestampMs = decoded.timestampMs ?: outerTimestamp)
    }

    private fun structuredPayloadStart(line: String): Int? {
        val hasMillis = line.length >= 25 &&
            line.getOrNull(19) == '.' &&
            line.substring(23, 25) == "  "
        if (hasMillis && parseTimestamp(line) != null && line.startsWith(PREFIX, 25)) {
            return 25
        }

        val withoutMillis = line.length >= 21 &&
            line.substring(19, 21) == "  "
        if (withoutMillis && parseTimestamp(line) != null && line.startsWith(PREFIX, 21)) {
            return 21
        }
        return null
    }

    private fun parseTimestamp(line: String): Long? {
        val hasMillis = line.length >= 23 && line.getOrNull(19) == '.'
        val timestampLength = if (hasMillis) 23 else 19
        val pattern = if (hasMillis) "yyyy-MM-dd HH:mm:ss.SSS" else "yyyy-MM-dd HH:mm:ss"
        val timestampText = line.take(timestampLength)
        if (timestampText.length != pattern.length) return null

        return try {
            SimpleDateFormat(pattern, Locale.getDefault()).apply {
                isLenient = false
            }.parse(timestampText)?.time
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeNullable(value: String?): String =
        value?.let { "v" + URLEncoder.encode(it, UTF_8) } ?: "-"

    private fun decodeNullable(value: String): String? {
        if (value == "-") return null
        require(value.startsWith("v")) { "Invalid nullable field" }
        return URLDecoder.decode(value.substring(1), UTF_8)
    }

    private fun encodeArguments(arguments: Map<String, DiagnosticLogValue>): String =
        arguments.toSortedMap().entries.joinToString(";") { (key, value) ->
            val encodedValue = when (value) {
                is DiagnosticLogValue.Text -> "s:" + URLEncoder.encode(value.value, UTF_8)
                is DiagnosticLogValue.BooleanValue -> "b:" + value.value.toString()
                is DiagnosticLogValue.NumberValue -> "n:" + URLEncoder.encode(value.value, UTF_8)
                DiagnosticLogValue.NullValue -> "z:"
            }
            URLEncoder.encode(key, UTF_8) + "=" + encodedValue
        }

    private fun decodeArguments(encoded: String): Map<String, DiagnosticLogValue>? {
        if (encoded.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, DiagnosticLogValue>()
        for (entry in splitPreservingEmpty(encoded, ';')) {
            val separator = entry.indexOf('=')
            if (separator < 0) return null
            val key = URLDecoder.decode(entry.substring(0, separator), UTF_8)
            val encodedValue = entry.substring(separator + 1)
            val typeSeparator = encodedValue.indexOf(':')
            val value = if (typeSeparator != 1) {
                // SMLOG2 records written before typed arguments stored every
                // argument as a plain URL-encoded string.
                DiagnosticLogValue.Text(URLDecoder.decode(encodedValue, UTF_8))
            } else {
                val payload = encodedValue.substring(2)
                when (encodedValue[0]) {
                    's' -> DiagnosticLogValue.Text(URLDecoder.decode(payload, UTF_8))
                    'b' -> when (payload) {
                        "true" -> DiagnosticLogValue.BooleanValue(true)
                        "false" -> DiagnosticLogValue.BooleanValue(false)
                        else -> return null
                    }
                    'n' -> {
                        val number = URLDecoder.decode(payload, UTF_8)
                        if (number.toBigDecimalOrNull() == null) return null
                        DiagnosticLogValue.NumberValue(number)
                    }
                    'z' -> {
                        if (payload.isNotEmpty()) return null
                        DiagnosticLogValue.NullValue
                    }
                    else -> return null
                }
            }
            if (result.containsKey(key)) return null
            result[key] = value
        }
        return result
    }

    private fun splitPreservingEmpty(value: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        value.forEachIndexed { index, char ->
            if (char == delimiter) {
                result += value.substring(start, index)
                start = index + 1
            }
        }
        result += value.substring(start)
        return result
    }
}
