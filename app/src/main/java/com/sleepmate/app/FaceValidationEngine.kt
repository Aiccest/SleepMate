package com.sleepmate.app

import kotlin.math.max
import kotlin.math.min

internal data class FaceFrameValidation(
    val acceptedIndexes: Set<Int>,
    val rejectionReasons: List<String?>
)

/**
 * Applies geometric face admission and keeps a short-lived face identity using
 * bounding-box IoU. A matching prior face wins over a larger bystander. If no
 * eligible face overlaps the prior target, the evidence generation is ended
 * and the largest eligible face becomes the new target.
 *
 * One missing frame is tolerated for IoU reacquisition. After the second
 * consecutive miss, the next usable frame starts a new target evidence generation.
 */
internal class FaceValidationEngine {

    private var hasCurrentTarget = false
    private var consecutiveUnusableFrames = 0
    private var targetEvidenceGeneration = 0L
    private var previousTarget: MlKitFaceBox? = null
    fun evidenceGeneration(): Long = targetEvidenceGeneration

    /** A technical failure breaks continuity but is not counted as a missing-face frame. */
    fun onTechnicalFailure() {
        endCurrentEvidenceEpoch()
    }

    fun resetEvidenceState() {
        endCurrentEvidenceEpoch()
    }

    /**
     * Prefer an eligible face that overlaps the previous target. If none does,
     * end the previous evidence generation and select the largest eligible face.
     * One missing frame is tolerated so the prior target can be reacquired by IoU.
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

        val previous = previousTarget
        val trackedIndex = previous?.let { prior ->
            acceptedIndexes
                .map { index ->
                    index to intersectionOverUnion(prior, candidates[index])
                }
                // IoU alone can still associate a substantially resized box when
                // the boxes share a center. Reject gross area jumps before matching.
                .filter { (index, iou) ->
                    iou >= MIN_TRACKING_IOU &&
                        hasComparableFaceArea(prior, candidates[index])
                }
                .maxByOrNull { (_, iou) -> iou }
                ?.first
        }
        // Decide the next target before mutating state. A non-overlapping face
        // replaces the current target in one transition, so its evidence generation
        // advances exactly once rather than once for ending and again for starting.
        // If no candidate was accepted, recordUnusableFrame() above retains the
        // previous box for one-frame IoU reacquisition.
        val targetIndex = trackedIndex ?: acceptedIndexes.maxBy { index ->
            faceArea(candidates[index])
        }
        val replacingTarget = trackedIndex == null && hasCurrentTarget
        if (!hasCurrentTarget || replacingTarget) {
            targetEvidenceGeneration++
        }
        hasCurrentTarget = true
        previousTarget = candidates[targetIndex]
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
            previousTarget = null
            targetEvidenceGeneration++
        }
    }

    private fun faceArea(face: MlKitFaceBox): Double =
        (face.right - face.left).toDouble() * (face.bottom - face.top).toDouble()

    private fun hasComparableFaceArea(first: MlKitFaceBox, second: MlKitFaceBox): Boolean {
        val firstArea = faceArea(first)
        val secondArea = faceArea(second)
        if (!firstArea.isFinite() || !secondArea.isFinite() || firstArea <= 0.0 || secondArea <= 0.0) {
            return false
        }
        val areaRatio = secondArea / firstArea
        return areaRatio in MIN_TRACKING_AREA_RATIO..MAX_TRACKING_AREA_RATIO
    }

    private fun intersectionOverUnion(first: MlKitFaceBox, second: MlKitFaceBox): Float {
        val left = max(first.left, second.left)
        val top = max(first.top, second.top)
        val right = min(first.right, second.right)
        val bottom = min(first.bottom, second.bottom)
        val intersection = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)
        val union = faceArea(first) + faceArea(second) - intersection
        return if (union > 0.0 && union.isFinite()) (intersection / union).toFloat() else 0f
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
        const val MIN_TRACKING_IOU = 0.20f
        // Keep IoU continuity only when the detected box area remains within
        // a conservative 2x band; larger jumps are treated as a new target.
        const val MIN_TRACKING_AREA_RATIO = 0.5
        const val MAX_TRACKING_AREA_RATIO = 2.0
        private const val MAX_UNUSABLE_FRAMES = 1
    }
}
