package com.sleepmate.app

import kotlin.math.max
import kotlin.math.min

internal data class FaceFrameValidation(
    val acceptedIndexes: Set<Int>,
    val rejectionReasons: List<String?>
)

/**
 * Applies geometric face admission and selects the largest eligible face
 * independently on every frame. No cross-frame face tracking is performed.
 *
 * One missing frame is tolerated. After the second consecutive miss, the next
 * usable frame starts a new target evidence generation.
 */
internal class FaceValidationEngine {

    private var hasCurrentTarget = false
    private var consecutiveUnusableFrames = 0
    private var targetEvidenceGeneration = 0L
    fun evidenceGeneration(): Long = targetEvidenceGeneration

    /** A technical failure breaks continuity but is not counted as a missing-face frame. */
    fun onTechnicalFailure() {
        endCurrentEvidenceEpoch()
    }

    fun resetEvidenceState() {
        endCurrentEvidenceEpoch()
    }

    /**
     * Select the largest eligible face on every frame. The target may change
     * when another face becomes larger; position-based identity tracking is
     * intentionally not used.
     */
    fun targetMlKitIndexForFrame(
        candidates: List<MlKitFaceBox>,
        acceptedIndexes: Set<Int>
    ): Int? {
        // The shared core passes only indexes returned by validateMlKitFrameDetailed()
        // for this exact candidate list.
        if (acceptedIndexes.isEmpty()) {
            recordUnusableFrame()
            return null
        }

        val targetIndex = acceptedIndexes.maxBy { index ->
            val face = candidates[index]
            (face.right - face.left).toDouble() * (face.bottom - face.top).toDouble()
        }

        if (!hasCurrentTarget) {
            targetEvidenceGeneration++
            hasCurrentTarget = true
        }
        consecutiveUnusableFrames = 0
        return targetIndex
    }

    private fun recordUnusableFrame() {
        if (hasCurrentTarget) {
            consecutiveUnusableFrames++
            if (consecutiveUnusableFrames > MAX_UNUSABLE_FRAMES) endCurrentEvidenceEpoch()
        }
    }

    private fun endCurrentEvidenceEpoch() {
        if (hasCurrentTarget) {
            hasCurrentTarget = false
            consecutiveUnusableFrames = 0
            targetEvidenceGeneration++
        }
    }

    /** Apply the configured face-width and visible-area acceptance gates to ML Kit boxes. */
    fun validateMlKitFrameDetailed(
        candidates: List<MlKitFaceBox>,
        frameWidth: Int,
        frameHeight: Int
    ): FaceFrameValidation {
        if (candidates.isEmpty()) return FaceFrameValidation(emptySet(), emptyList())
        val accepted = linkedSetOf<Int>()
        val rejectionReasons = candidates.mapIndexed { index, face ->
            val width = face.right - face.left
            val height = face.bottom - face.top
            val ratio = if (frameWidth > 0) width / frameWidth.toFloat() else 0f
            val boxArea = width * height
            val visibleWidth = (min(frameWidth.toFloat(), face.right) - max(0f, face.left)).coerceAtLeast(0f)
            val visibleHeight = (min(frameHeight.toFloat(), face.bottom) - max(0f, face.top)).coerceAtLeast(0f)
            val visibleArea = visibleWidth * visibleHeight
            val visibleRatio = if (boxArea > 0f) visibleArea / boxArea else 0f
            val reason = when {
                frameWidth <= 0 || frameHeight <= 0 -> "invalid_frame_dimensions"
                !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f -> "invalid_face_bounds"
                face.right <= 0f || face.bottom <= 0f || face.left >= frameWidth || face.top >= frameHeight -> "face_bounds_outside_image"
                !(visibleRatio >= PRODUCTION_MINIMUM_VISIBLE_AREA_RATIO) -> "face_bounds_exceed_image"
                ratio < MIN_FACE_WIDTH_RATIO -> "face_too_small"
                else -> null
            }
            if (reason == null) accepted += index
            reason
        }
        return FaceFrameValidation(accepted, rejectionReasons)
    }

    fun diagnosticSnapshot(candidates: List<MlKitFaceBox>, frameWidth: Int, frameHeight: Int): String {
        if (candidates.isEmpty()) return "candidates=0"
        return candidates.take(4).mapIndexed { index, face ->
            val width = (face.right - face.left).toInt()
            val height = (face.bottom - face.top).toInt()
            val ratio = if (frameWidth > 0) width.toFloat() / frameWidth else null
            "face$index{box=[${face.left.toInt()},${face.top.toInt()},${face.right.toInt()},${face.bottom.toInt()}]," +
                "size=${width}x${height},widthPct=${ratio?.let { String.format(java.util.Locale.US, "%.2f", it * 100f) } ?: "n/a"}}"
        }.joinToString(";")
    }

    companion object {
        const val MIN_FACE_WIDTH_RATIO = 0.05f
        const val PRODUCTION_MINIMUM_VISIBLE_AREA_RATIO = 0.45f
        private const val MAX_UNUSABLE_FRAMES = 1
    }
}
