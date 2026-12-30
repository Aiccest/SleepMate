package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraWindowDecisionPolicyTest {
    @Test
    fun reliableBilateralClosedEvidenceConfirmsSleep() {
        assertEquals(
            CameraWindowAction.CONFIRM_SLEEP,
            decideCameraWindowAction(true, sleepCandidate = true, awakeConfirmed = false)
        )
    }

    @Test
    fun reliableOpenEyesConfirmAwake() {
        assertEquals(
            CameraWindowAction.CONFIRM_AWAKE,
            decideCameraWindowAction(true, sleepCandidate = false, awakeConfirmed = true)
        )
    }

    @Test
    fun invalidAnalysisNeverConfirmsSleepEvenWhenSleepFlagIsSet() {
        assertEquals(
            CameraWindowAction.INCONCLUSIVE,
            decideCameraWindowAction(false, sleepCandidate = true, awakeConfirmed = false)
        )
    }

    @Test
    fun missingAnalysisNeverConfirmsSleep() {
        assertEquals(
            CameraWindowAction.INCONCLUSIVE,
            decideCameraWindowAction(null, sleepCandidate = null, awakeConfirmed = null)
        )
    }

    @Test
    fun inconclusiveValidWindowRemainsInconclusive() {
        assertEquals(
            CameraWindowAction.INCONCLUSIVE,
            decideCameraWindowAction(true, sleepCandidate = false, awakeConfirmed = false)
        )
    }

    @Test
    fun sleepEvidenceWinsIfMalformedResultSetsBothFlags() {
        assertEquals(
            CameraWindowAction.CONFIRM_SLEEP,
            decideCameraWindowAction(true, sleepCandidate = true, awakeConfirmed = true)
        )
    }

    @Test
    fun inconclusiveResultShowsPromptOnlyWithOverlayPermission() {
        assertEquals(
            InconclusiveFallbackAction.SHOW_CONFIRMATION,
            decideInconclusiveFallback(canDrawOverlays = true)
        )
    }

    @Test
    fun missingOverlayPermissionSkipsRoundAndRetriesInsteadOfProtecting() {
        assertEquals(
            InconclusiveFallbackAction.SKIP_AND_RETRY,
            decideInconclusiveFallback(canDrawOverlays = false)
        )
    }
}
