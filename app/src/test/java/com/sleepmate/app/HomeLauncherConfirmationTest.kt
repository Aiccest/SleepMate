package com.sleepmate.app

import android.app.usage.UsageEvents
import android.os.Build
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLauncherConfirmationTest {
    @Test
    fun confirmsLauncherWhenSelectedVideoAppRemainsVisibleInFloatingWindow() {
        // The selected app may remain PAUSED-visible in picture-in-picture.
        // HOME confirmation must use the latest RESUMED page, not selected-app visibility.
        assertTrue(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = true,
                freshResumedEvent = true,
                latestResumedPackage = "com.android.launcher",
                homePackage = "com.android.launcher"
            )
        )
    }

    @Test
    fun reducerRecognizesLauncherWhileSelectedVideoActivityRemainsVisible() {
        val state = UsageActivityState()
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "com.example.video", "PlayerActivity",
            Build.VERSION_CODES.Q, 1_000L
        )
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_PAUSED, "com.example.video", "PlayerActivity",
            Build.VERSION_CODES.Q, 1_100L
        )

        val homeRequestAt = 1_200L
        val launcherResumeAt = 1_300L
        reduceUsageActivityState(
            state, UsageEvents.Event.ACTIVITY_RESUMED, "com.android.launcher", "HomeActivity",
            Build.VERSION_CODES.Q, launcherResumeAt
        )

        assertTrue(state.visibleActivityKeys.contains("com.example.video\u0000PlayerActivity"))
        assertTrue(state.pausedVisibleActivityKeys.contains("com.example.video\u0000PlayerActivity"))
        assertTrue(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = true,
                freshResumedEvent = launcherResumeAt > homeRequestAt,
                latestResumedPackage = state.latestActivityKey?.substringBefore('\u0000'),
                homePackage = "com.android.launcher"
            )
        )
    }

    @Test
    fun doesNotConfirmWhileSelectedAppIsStillTheLatestResumedPage() {
        assertFalse(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = true,
                freshResumedEvent = true,
                latestResumedPackage = "com.example.video",
                homePackage = "com.android.launcher"
            )
        )
    }

    @Test
    fun doesNotConfirmWithoutSuccessfulFreshUsageEventQuery() {
        assertFalse(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = false,
                freshResumedEvent = true,
                latestResumedPackage = "com.android.launcher",
                homePackage = "com.android.launcher"
            )
        )
        assertFalse(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = true,
                freshResumedEvent = false,
                latestResumedPackage = "com.android.launcher",
                homePackage = "com.android.launcher"
            )
        )
    }

    @Test
    fun doesNotConfirmWhenNoLauncherPageIsResumed() {
        assertFalse(
            isHomeLauncherConfirmed(
                usageQuerySucceeded = true,
                freshResumedEvent = true,
                latestResumedPackage = null,
                homePackage = "com.android.launcher"
            )
        )
    }
}
