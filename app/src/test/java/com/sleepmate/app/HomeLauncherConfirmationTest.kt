package com.sleepmate.app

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
