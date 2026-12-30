package com.sleepmate.app

/**
 * Evaluates awake evidence in priority order.
 *
 * The original awake/UNKNOWN thresholds remain the primary rule. Comparing
 * OPEN evidence against UNKNOWN evidence is only a fallback when the original
 * rule does not pass. The fallback also requires at least three OPEN frames so
 * a single transient classification cannot confirm wakefulness.
 */
private const val MIN_FALLBACK_OPEN_FRAMES = 3
internal fun evaluateAwakeConfirmationReason(
    hasMinimumEvidence: Boolean,
    awakeRatio: Float,
    unknownRatio: Float,
    openFrames: Int,
    unknownFrames: Int,
    minimumAwakeRatio: Float,
    maximumUnknownRatio: Float
): String? {
    if (!hasMinimumEvidence) return null

    return when {
        awakeRatio >= minimumAwakeRatio && unknownRatio <= maximumUnknownRatio ->
            "original_thresholds"
        openFrames >= MIN_FALLBACK_OPEN_FRAMES && openFrames >= unknownFrames ->
            "open_frames_gte_unknown_frames"
        else -> null
    }
}

/**
 * A sleep candidate requires repeated bilateral CLOSED observations.
 * NOT_BOTH_OPEN is deliberately insufficient: one closed eye is not proof
 * that both eyes are closed, and UNKNOWN frames never enter the closed ratio.
 */
internal fun evaluateSleepCandidateReason(
    reliableEyeFrames: Int,
    closedEyeFrames: Int,
    observationDurationMs: Long,
    unknownRatio: Float,
    minimumReliableFrames: Int,
    minimumObservationDurationMs: Long,
    minimumClosedRatio: Float,
    maximumUnknownRatio: Float
): String? {
    if (reliableEyeFrames < minimumReliableFrames ||
        observationDurationMs < minimumObservationDurationMs
    ) return null

    val closedRatio = closedEyeFrames.toFloat() / reliableEyeFrames
    return if (
        closedRatio >= minimumClosedRatio &&
        unknownRatio <= maximumUnknownRatio
    ) {
        "reliable_bilateral_closed_eye_evidence"
    } else null
}
