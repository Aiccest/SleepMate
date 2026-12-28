package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DiagnosticLogRecordCodecTest {
    @Test
    fun roundTripPreservesAllStructuredFieldsAndUnicode() {
        val original = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = "foreground_changed",
            category = "runtime",
            severity = "warning",
            arguments = mapOf(
                "package" to DiagnosticLogValue.Text("com.example.reader"),
                "state" to DiagnosticLogValue.Text("可见|RESUMED;foreground=true"),
                "detail" to DiagnosticLogValue.Text("value=a&b=c"),
                "enabled" to DiagnosticLogValue.BooleanValue(true),
                "attempt" to DiagnosticLogValue.NumberValue("3"),
                "optional" to DiagnosticLogValue.NullValue
            ),
            rawMessage = "异常信息：IllegalStateException | sample\nsecond line",
            persistenceId = "persist-123"
        )

        assertEquals(original, DiagnosticLogRecordCodec.decode(DiagnosticLogRecordCodec.encode(original)))
    }

    @Test
    fun nullableFieldsRemainDistinctFromEmptyStrings() {
        val original = DiagnosticLogRecord(
            timestampMs = null,
            eventId = "",
            category = null,
            severity = "info",
            arguments = mapOf("" to DiagnosticLogValue.Text("")),
            rawMessage = "",
            persistenceId = null
        )
        assertEquals(original, DiagnosticLogRecordCodec.decode(DiagnosticLogRecordCodec.encode(original)))
    }

    @Test
    fun malformedOrUnknownRecordsAreNotPartiallyDecoded() {
        assertNull(DiagnosticLogRecordCodec.decode("SMLOG3|future"))
        assertNull(DiagnosticLogRecordCodec.decode("SMLOG2|only-one-field"))
        assertNull(DiagnosticLogRecordCodec.decode("SMLOG2|vnot-a-number|vfoo|vbar|vinfo||-| -"))
    }

    @Test
    fun previouslyStoredStringArgumentsRemainReadable() {
        val encoded = "SMLOG2|v1798000123456|vlegacy_event|vruntime|vinfo|flag=false;attempt=5000|vlegacy_message|vstable-id"
        val decoded = DiagnosticLogRecordCodec.decode(encoded)!!
        assertEquals(DiagnosticLogValue.Text("false"), decoded.arguments["flag"])
        assertEquals(DiagnosticLogValue.Text("5000"), decoded.arguments["attempt"])
    }

    @Test
    fun typedArgumentValuesRemainDistinctFromText() {
        val original = DiagnosticLogRecord(
            timestampMs = 1_798_000_123_456L,
            eventId = "typed_arguments",
            category = "runtime",
            arguments = mapOf(
                "textFalse" to DiagnosticLogValue.Text("false"),
                "booleanFalse" to DiagnosticLogValue.BooleanValue(false),
                "number" to DiagnosticLogValue.NumberValue("5000"),
                "nullValue" to DiagnosticLogValue.NullValue
            ),
            rawMessage = "typed argument check"
        )

        assertEquals(original, DiagnosticLogRecordCodec.decode(DiagnosticLogRecordCodec.encode(original)))
    }

    @Test
    fun legacyLineIsWrappedWithoutChangingItsOriginalText() {
        val line = "2026-12-27 18:20:30.125  前台=true action=RECOVER error=IllegalStateException: sample"
        val record = DiagnosticLogRecordCodec.fromLegacyLine(line)
        assertNotNull(record.timestampMs)
        assertNull(record.eventId)
        assertNull(record.category)
        assertEquals("info", record.severity)
        assertEquals(line, record.rawMessage)
    }

    @Test
    fun legacyLineWithoutMillisecondsRemainsReadable() {
        val line = "2026-12-27 18:20:30  legacy diagnostic entry"
        val record = DiagnosticLogRecordCodec.fromLegacyLine(line)
        assertNotNull(record.timestampMs)
        assertEquals(line, record.rawMessage)
    }

    @Test
    fun malformedLegacyTimestampDoesNotDiscardOriginalLine() {
        val line = "not-a-timestamp  legacy diagnostic entry"
        val record = DiagnosticLogRecordCodec.fromLegacyLine(line)
        assertNull(record.timestampMs)
        assertEquals(line, record.rawMessage)
        assertNull(record.eventId)
    }

    @Test
    fun timestampPrefixedStructuredRecordIsDecodedForTheExistingLogReader() {
        val prefix = "2026-12-27 18:20:30.125"
        val outerTimestamp = DiagnosticLogRecordCodec.fromLegacyLine("$prefix  placeholder").timestampMs!!
        val original = DiagnosticLogRecord(
            timestampMs = outerTimestamp,
            eventId = "foreground_changed",
            category = "runtime",
            severity = "warning",
            arguments = mapOf("state" to DiagnosticLogValue.Text("visible")),
            rawMessage = "foreground state changed",
            persistenceId = "stable-id"
        )
        val storedLine = "$prefix  " + DiagnosticLogRecordCodec.encode(original)
        assertEquals(original, DiagnosticLogRecordCodec.decodeOrLegacy(storedLine))
    }

    @Test
    fun structuredRecordWithTimestampMismatchFallsBackToUntouchedLegacyLine() {
        val prefix = "2026-12-27 18:20:30.125"
        val outerTimestamp = DiagnosticLogRecordCodec.fromLegacyLine("$prefix  placeholder").timestampMs!!
        val encoded = DiagnosticLogRecordCodec.encode(
            DiagnosticLogRecord(
                timestampMs = outerTimestamp + 1,
                eventId = "foreground_changed",
                category = "runtime",
                severity = "info",
                rawMessage = "structured payload"
            )
        )
        val storedLine = "$prefix  $encoded"
        val decoded = DiagnosticLogRecordCodec.decodeOrLegacy(storedLine)
        assertNull(decoded.eventId)
        assertEquals(storedLine, decoded.rawMessage)
        assertEquals(outerTimestamp, decoded.timestampMs)
    }

    @Test
    fun malformedTimestampPrefixedEnvelopeFallsBackToUntouchedLegacyLine() {
        val storedLine = "2026-12-27 18:20:30.125  SMLOG2|broken"
        val decoded = DiagnosticLogRecordCodec.decodeOrLegacy(storedLine)
        assertNull(decoded.eventId)
        assertEquals(storedLine, decoded.rawMessage)
    }
 
    @Test
    fun timestampPrefixedEnvelopeRestoresTheOriginalVisibleLine() {
        val timestampPrefix = "2026-12-27 18:20:30.125"
        val timestamp = DiagnosticLogRecordCodec.fromLegacyLine("$timestampPrefix  legacy").timestampMs!!
        val message = "服务实例已启动；error=IllegalStateException: sample"
        val record = DiagnosticLogRecord(
            timestampMs = timestamp,
            eventId = null,
            category = null,
            severity = "info",
            rawMessage = message,
            persistenceId = "stable-persistence-id"
        )
        val stored = DiagnosticLogRecordCodec.encodeTimestampPrefixedLine(timestampPrefix, record)

        assertEquals(
            "$timestampPrefix  $message",
            DiagnosticLogRecordCodec.decodeTimestampPrefixedDisplayLine(stored)
        )
        assertEquals(record, DiagnosticLogRecordCodec.decodeOrLegacy(stored))
    }

    @Test
    fun legacyTimestampPrefixedLineIsNotMistakenForAnEnvelope() {
        val legacy = "2026-12-27 18:20:30.125  old diagnostic text"
        assertNull(DiagnosticLogRecordCodec.decodeTimestampPrefixedDisplayLine(legacy))
        assertEquals(legacy, DiagnosticLogRecordCodec.fromLegacyLine(legacy).rawMessage)
    }

}
