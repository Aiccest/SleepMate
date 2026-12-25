package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostSleepForegroundReentryGateTest {
    @Test
    fun visibleButNotForegroundRemainsSuppressedAcrossRepeatedSnapshots() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        repeat(3) {
            assertTrue(gate.shouldSuppress(setOf("reader"), isActuallyForeground = false))
            assertTrue(gate.isArmed)
        }
    }

    @Test
    fun actualForegroundReentryReleasesGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertFalse(gate.shouldSuppress(setOf("reader"), isActuallyForeground = true))
        assertFalse(gate.isArmed)
        assertFalse(gate.shouldSuppress(setOf("reader"), isActuallyForeground = false))
    }

    @Test
    fun changedSelectionClearsOldGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertFalse(gate.shouldSuppress(setOf("video"), isActuallyForeground = false))
        assertFalse(gate.isArmed)
    }

    @Test
    fun emptySelectionDoesNotArmGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(emptySet())

        assertFalse(gate.isArmed)
        assertFalse(gate.shouldSuppress(emptySet(), isActuallyForeground = false))
    }
}
