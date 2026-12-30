package com.sleepmate.app

/** Terminal interpretation of one completed camera analysis window. */
internal enum class CameraWindowAction {
    CONFIRM_SLEEP,
    CONFIRM_AWAKE,
    INCONCLUSIVE
}

/** Safe fallback when eye state could not be classified. */
internal enum class InconclusiveFallbackAction {
    SHOW_CONFIRMATION,
    SKIP_AND_RETRY
}

/**
 * Contradictory terminal flags are inconclusive: malformed dual-positive
 * results must never be treated as sufficient evidence to confirm sleep.
 * Missing or invalid analysis can never be interpreted as sleep or awake.
 */
internal fun decideCameraWindowAction(
    analysisWindowValid: Boolean?,
    sleepCandidate: Boolean?,
    awakeConfirmed: Boolean?
): CameraWindowAction = when {
    analysisWindowValid != true -> CameraWindowAction.INCONCLUSIVE
    sleepCandidate == true && awakeConfirmed == true -> CameraWindowAction.INCONCLUSIVE
    sleepCandidate == true -> CameraWindowAction.CONFIRM_SLEEP
    awakeConfirmed == true -> CameraWindowAction.CONFIRM_AWAKE
    else -> CameraWindowAction.INCONCLUSIVE
}

/**
 * An inconclusive camera result may only enter the timed confirmation overlay
 * when the user granted overlay permission. Otherwise the current round is
 * skipped and normal monitoring retries later; it must not trigger protection.
 */
internal fun decideInconclusiveFallback(
    canDrawOverlays: Boolean
): InconclusiveFallbackAction = if (canDrawOverlays) {
    InconclusiveFallbackAction.SHOW_CONFIRMATION
} else {
    InconclusiveFallbackAction.SKIP_AND_RETRY
}
