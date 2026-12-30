package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceValidationEngineTest {

    private fun face(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float
    ) = MlKitFaceBox(
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        keypoints = emptyList()
    )

    @Test
    fun mlKitValidationAcceptsAValidFaceAtTheMinimumWidthRatio() {
        val result = FaceValidationEngine().validateMlKitFrameDetailed(
            candidates = listOf(face(0f, 0f, 32f, 80f)),
            frameWidth = 640,
            frameHeight = 480
        )
        assertEquals(setOf(0), result.acceptedIndexes)
        assertEquals(null, result.rejectionReasons.single())
    }

    @Test
    fun mlKitValidationRejectsNonFiniteAndDegenerateBounds() {
        val result = FaceValidationEngine().validateMlKitFrameDetailed(
            candidates = listOf(
                face(Float.NaN, 0f, 100f, 100f),
                face(10f, 10f, Float.POSITIVE_INFINITY, 100f),
                face(20f, 20f, 20f, 100f)
            ),
            frameWidth = 640,
            frameHeight = 480
        )
        assertTrue(result.acceptedIndexes.isEmpty())
        assertEquals(
            listOf("invalid_face_bounds", "invalid_face_bounds", "invalid_face_bounds"),
            result.rejectionReasons
        )
    }

    @Test
    fun productionVisibleAreaThresholdCanAcceptPartialFaceCrop() {
        val result = FaceValidationEngine().validateMlKitFrameDetailed(
            candidates = listOf(face(-20f, 0f, 80f, 100f)),
            frameWidth = 640,
            frameHeight = 480
        )
        assertEquals(null, result.rejectionReasons.single())
    }

    @Test
    fun invalidFrameDimensionsRejectEveryCandidate() {
        val result = FaceValidationEngine().validateMlKitFrameDetailed(
            candidates = listOf(face(0f, 0f, 100f, 100f)),
            frameWidth = 0,
            frameHeight = 480
        )
        assertTrue(result.acceptedIndexes.isEmpty())
        assertEquals("invalid_frame_dimensions", result.rejectionReasons.single())
    }

    @Test
    fun uniqueAcceptedFaceIsUsableImmediatelyWithoutThreeFrameIouLock() {
        val engine = FaceValidationEngine()
        val candidate = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        assertTrue(engine.evidenceGeneration() > 0L)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
    }

    @Test
    fun multipleAcceptedFacesSelectTheLargestFaceAsTheSingleTarget() {
        val engine = FaceValidationEngine()
        val smaller = face(100f, 100f, 220f, 220f)
        val larger = face(320f, 80f, 500f, 260f)
        assertEquals(1, engine.targetMlKitIndexForFrame(listOf(smaller, larger), setOf(0, 1)))
    }

    @Test
    fun largerBystanderDoesNotReplaceTrackedFaceWhenIouMatches() {
        val engine = FaceValidationEngine()
        val firstFrameSmall = face(100f, 100f, 220f, 220f)
        val firstFrameLarge = face(320f, 80f, 500f, 260f)
        assertEquals(1, engine.targetMlKitIndexForFrame(
            listOf(firstFrameSmall, firstFrameLarge), setOf(0, 1)
        ))

        // The tracked face is now smaller, but still overlaps its previous box strongly.
        val nextFrameLargeBystander = face(60f, 60f, 280f, 280f)
        val trackedFace = face(330f, 90f, 490f, 250f)
        val generation = engine.evidenceGeneration()
        assertEquals(1, engine.targetMlKitIndexForFrame(
            listOf(nextFrameLargeBystander, trackedFace), setOf(0, 1)
        ))
        assertEquals(generation, engine.evidenceGeneration())
    }

    @Test
    fun trackingFallsBackToLargestFaceWhenNoCandidateOverlapsPreviousTarget() {
        val engine = FaceValidationEngine()
        val original = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(original), setOf(0)))
        val originalGeneration = engine.evidenceGeneration()
        val distantSmall = face(400f, 100f, 500f, 200f)
        val distantLarge = face(300f, 250f, 500f, 450f)
        assertEquals(1, engine.targetMlKitIndexForFrame(
            listOf(distantSmall, distantLarge), setOf(0, 1)
        ))
        assertEquals(originalGeneration + 1L, engine.evidenceGeneration())
    }

    @Test
    fun overlappingBoxWithFourfoldAreaJumpDoesNotInheritPreviousTarget() {
        val engine = FaceValidationEngine()
        val original = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(original), setOf(0)))
        val generation = engine.evidenceGeneration()

        // Same center and sufficient raw IoU, but a 4x area jump is not a
        // trustworthy continuation of the same tracked face.
        val resized = face(70f, 70f, 250f, 250f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(resized), setOf(0)))
        assertEquals(generation + 1L, engine.evidenceGeneration())
    }

    @Test
    fun moderateAreaChangeCanStillReacquireTrackedFace() {
        val engine = FaceValidationEngine()
        val original = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(original), setOf(0)))
        val generation = engine.evidenceGeneration()

        val slightlyLarger = face(90f, 90f, 230f, 230f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(slightlyLarger), setOf(0)))
        assertEquals(generation, engine.evidenceGeneration())
    }

    @Test
    fun oneMissingFramePreservesThePriorBoxForIouReacquisition() {
        val engine = FaceValidationEngine()
        val original = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(original), setOf(0)))
        assertEquals(null, engine.targetMlKitIndexForFrame(emptyList(), emptySet()))
        val bystander = face(50f, 50f, 250f, 250f)
        val reacquired = face(110f, 105f, 230f, 225f)
        val generation = engine.evidenceGeneration()
        assertEquals(1, engine.targetMlKitIndexForFrame(
            listOf(bystander, reacquired), setOf(0, 1)
        ))
        assertEquals(generation, engine.evidenceGeneration())
    }

    @Test
    fun differentFaceAfterOneMissingFrameStartsANewEvidenceGeneration() {
        val engine = FaceValidationEngine()
        val original = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(original), setOf(0)))
        val originalGeneration = engine.evidenceGeneration()

        assertEquals(null, engine.targetMlKitIndexForFrame(emptyList(), emptySet()))
        val differentFace = face(420f, 100f, 540f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(differentFace), setOf(0)))
        assertEquals(originalGeneration + 1L, engine.evidenceGeneration())
    }

    @Test
    fun onlyRemainingEligibleFaceIsSelectedImmediatelyRegardlessOfPosition() {
        val engine = FaceValidationEngine()
        val primary = face(320f, 80f, 500f, 260f)
        val otherPerson = face(70f, 70f, 270f, 270f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(primary), setOf(0)))
        val primaryGeneration = engine.evidenceGeneration()
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(otherPerson), setOf(0)))
        assertEquals(primaryGeneration + 1L, engine.evidenceGeneration())
    }

    @Test
    fun aSecondSmallerAcceptedFaceDoesNotHideThePrimaryTarget() {
        val engine = FaceValidationEngine()
        val primary = face(100f, 100f, 260f, 260f)
        val secondary = face(400f, 100f, 470f, 170f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(primary, secondary), setOf(0, 1)))
    }

    @Test
    fun oneUnusableFrameDoesNotBreakEvidenceButTwoConsecutiveFramesDo() {
        val engine = FaceValidationEngine()
        val candidate = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        val firstGeneration = engine.evidenceGeneration()

        assertEquals(null, engine.targetMlKitIndexForFrame(emptyList(), emptySet()))
        assertEquals(firstGeneration, engine.evidenceGeneration())
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        assertEquals(firstGeneration, engine.evidenceGeneration())

        assertEquals(null, engine.targetMlKitIndexForFrame(emptyList(), emptySet()))
        assertEquals(firstGeneration, engine.evidenceGeneration())
        assertEquals(null, engine.targetMlKitIndexForFrame(emptyList(), emptySet()))
        assertTrue(engine.evidenceGeneration() > firstGeneration)
        val missingGeneration = engine.evidenceGeneration()

        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        assertTrue(engine.evidenceGeneration() > missingGeneration)
    }

    @Test
    fun technicalFailureEndsEvidenceEpochWithoutPretendingItWasNoFaceEvidence() {
        val engine = FaceValidationEngine()
        val candidate = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        val firstGeneration = engine.evidenceGeneration()

        engine.onTechnicalFailure()
        assertTrue(engine.evidenceGeneration() > firstGeneration)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        assertTrue(engine.evidenceGeneration() > firstGeneration + 1L)
    }

    @Test
    fun rejectedDistantFaceDoesNotMakeTheOnlyAcceptedFaceAmbiguous() {
        val engine = FaceValidationEngine()
        val valid = face(100f, 100f, 220f, 220f)
        val tooSmall = face(500f, 100f, 520f, 130f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(valid, tooSmall), setOf(0)))
    }

    @Test
    fun resetWithoutCurrentTargetDoesNotCreateEvidenceEpoch() {
        val engine = FaceValidationEngine()
        val generation = engine.evidenceGeneration()
        engine.resetEvidenceState()
        assertEquals(generation, engine.evidenceGeneration())
    }

    @Test
    fun resetEvidenceStateEndsCurrentEvidenceEpoch() {
        val engine = FaceValidationEngine()
        val candidate = face(100f, 100f, 220f, 220f)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        val generation = engine.evidenceGeneration()
        engine.resetEvidenceState()
        assertTrue(engine.evidenceGeneration() > generation)
        assertEquals(0, engine.targetMlKitIndexForFrame(listOf(candidate), setOf(0)))
        assertTrue(engine.evidenceGeneration() > generation)
    }
}
