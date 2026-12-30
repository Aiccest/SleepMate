package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AwakeEvidencePolicyTest {

    @Test
    fun originalThresholdRuleHasPriorityOverFallback() {
        assertEquals(
            "original_thresholds",
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                awakeRatio = 0.40f,
                unknownRatio = 0.20f,
                openFrames = 4,
                unknownFrames = 2,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun relaxedAwakeThresholdAcceptsExactTwentyFiveAndSixtyPercentBoundaries() {
        assertEquals(
            "original_thresholds",
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                awakeRatio = 0.25f,
                unknownRatio = 0.60f,
                openFrames = 5,
                unknownFrames = 12,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun openVersusUnknownComparisonIsOnlyUsedAsFallback() {
        assertEquals(
            "open_frames_gte_unknown_frames",
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                awakeRatio = 0.20f,
                unknownRatio = 0.20f,
                openFrames = 3,
                unknownFrames = 1,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun fallbackRejectsOneOrTwoOpenFramesEvenWhenTheyOutnumberUnknown() {
        for (openFrames in 1..2) {
            assertEquals(
                null,
                evaluateAwakeConfirmationReason(
                    hasMinimumEvidence = true,
                    awakeRatio = 0.20f,
                    unknownRatio = 0.10f,
                    openFrames = openFrames,
                    unknownFrames = 0,
                    minimumAwakeRatio = 0.25f,
                    maximumUnknownRatio = 0.60f
                )
            )
        }
    }

    @Test
    fun fallbackAcceptsThreeOpenFramesWhenTheyOutnumberUnknown() {
        assertEquals(
            "open_frames_gte_unknown_frames",
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                awakeRatio = 0.20f,
                unknownRatio = 0.10f,
                openFrames = 3,
                unknownFrames = 1,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun fallbackDoesNotConfirmWhenUnknownEvidenceDominates() {
        assertEquals(
            null,
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                // OPEN is below 25%, UNKNOWN exceeds 60%, and UNKNOWN
                // frames outnumber OPEN frames, so neither rule may confirm.
                awakeRatio = 0.20f,
                unknownRatio = 0.61f,
                openFrames = 6,
                unknownFrames = 12,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun fallbackCannotConfirmAwakeWhenThereAreNoOpenOrUnknownFrames() {
        assertEquals(
            null,
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = true,
                awakeRatio = 0f,
                unknownRatio = 0f,
                openFrames = 0,
                unknownFrames = 0,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun neitherRuleCanConfirmBeforeMinimumEvidenceIsAvailable() {
        assertEquals(
            null,
            evaluateAwakeConfirmationReason(
                hasMinimumEvidence = false,
                awakeRatio = 1f,
                unknownRatio = 0f,
                openFrames = 0,
                unknownFrames = 0,
                minimumAwakeRatio = 0.25f,
                maximumUnknownRatio = 0.60f
            )
        )
    }

    @Test
    fun sleepCandidateRequiresRepeatedBilateralClosedEvidence() {
        assertEquals(
            "reliable_bilateral_closed_eye_evidence",
            evaluateSleepCandidateReason(
                reliableEyeFrames = 5,
                closedEyeFrames = 4,
                observationDurationMs = 1000L,
                unknownRatio = 0.20f,
                minimumReliableFrames = 5,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }

    @Test
    fun sleepCandidateRejectsInsufficientClosedRatio() {
        assertEquals(
            null,
            evaluateSleepCandidateReason(
                reliableEyeFrames = 5,
                closedEyeFrames = 3,
                observationDurationMs = 1200L,
                unknownRatio = 0.10f,
                minimumReliableFrames = 5,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }

    @Test
    fun sleepCandidateNeverTreatsUnknownAsClosed() {
        assertEquals(
            null,
            evaluateSleepCandidateReason(
                reliableEyeFrames = 5,
                closedEyeFrames = 5,
                observationDurationMs = 1200L,
                unknownRatio = 0.60f,
                minimumReliableFrames = 5,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }

    @Test
    fun sleepCandidateRequiresMinimumReliableFramesAndDuration() {
        assertEquals(
            null,
            evaluateSleepCandidateReason(
                reliableEyeFrames = 4,
                closedEyeFrames = 4,
                observationDurationMs = 999L,
                unknownRatio = 0f,
                minimumReliableFrames = 5,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }


    @Test
    fun sleepCandidateAcceptsExactClosedAndUnknownRatioBoundaries() {
        assertEquals(
            "reliable_bilateral_closed_eye_evidence",
            evaluateSleepCandidateReason(
                reliableEyeFrames = 10,
                closedEyeFrames = 8,
                observationDurationMs = 1000L,
                unknownRatio = 0.50f,
                minimumReliableFrames = 10,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }

    @Test
    fun sleepCandidateRejectsUnknownRatioJustAboveConfiguredMaximum() {
        assertEquals(
            null,
            evaluateSleepCandidateReason(
                reliableEyeFrames = 10,
                closedEyeFrames = 10,
                observationDurationMs = 1000L,
                unknownRatio = 0.51f,
                minimumReliableFrames = 10,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }

    @Test
    fun sleepCandidateRejectsDurationJustBelowMinimum() {
        assertEquals(
            null,
            evaluateSleepCandidateReason(
                reliableEyeFrames = 10,
                closedEyeFrames = 10,
                observationDurationMs = 999L,
                unknownRatio = 0f,
                minimumReliableFrames = 10,
                minimumObservationDurationMs = 1000L,
                minimumClosedRatio = 0.80f,
                maximumUnknownRatio = 0.50f
            )
        )
    }
}
