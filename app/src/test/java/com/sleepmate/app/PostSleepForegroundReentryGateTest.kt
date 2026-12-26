package com.sleepmate.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostSleepForegroundReentryGateTest {
    @Test
    fun visibleNotForegroundToForegroundReleasesGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = false))
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertFalse(gate.isArmed)
    }

    @Test
    fun leavingSelectedAppVisibilityReleasesGateForNormalFlow() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = false, isActuallyForeground = false))
        assertFalse(gate.isArmed)
        // Re-entry is no longer special-cased; the normal foreground flow owns it.
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
    }

    @Test
    fun firstSnapshotOutsideSelectedAppImmediatelyReturnsToNormalFlow() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = false, isActuallyForeground = false))
        assertFalse(gate.isArmed)
    }

    @Test
    fun repeatedVisibleNotForegroundSnapshotsRemainSuppressed() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        repeat(3) {
            assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = false))
            assertTrue(gate.isArmed)
        }
    }

    @Test
    fun firstForegroundSnapshotOnlyEstablishesBaseline() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertTrue(gate.isArmed)
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = false, isActuallyForeground = false))
        assertFalse(gate.isArmed)
    }

    @Test
    fun changedSelectionClearsOldGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertFalse(gate.shouldSuppress(setOf("video"), isVisible = false, isActuallyForeground = false))
        assertFalse(gate.isArmed)
    }

    @Test
    fun unknownVisibilityDoesNotClearGateOrOverwriteLastKnownState() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = false))
        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = null, isActuallyForeground = null))
        assertTrue(gate.isArmed)
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertFalse(gate.isArmed)
    }

    @Test
    fun unknownForegroundOnlyPreservesGateAndDoesNotOverwriteBaseline() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = false))
        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = null))
        assertTrue(gate.isArmed)
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertFalse(gate.isArmed)
    }

    @Test
    fun unknownVisibilityOnlyPreservesGateEvenWhenForegroundFlagIsFalse() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = null, isActuallyForeground = false))
        assertTrue(gate.isArmed)
    }

    @Test
    fun firstUnknownSnapshotKeepsGateUntilVisibilityIsConfirmedFalse() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = null, isActuallyForeground = null))
        assertTrue(gate.isArmed)
        assertFalse(gate.shouldSuppress(setOf("reader"), isVisible = false, isActuallyForeground = false))
        assertFalse(gate.isArmed)
    }

    @Test
    fun unknownSnapshotDoesNotOverwriteLastDefiniteForegroundState() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(setOf("reader"))

        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = null, isActuallyForeground = null))
        assertTrue(gate.shouldSuppress(setOf("reader"), isVisible = true, isActuallyForeground = true))
        assertTrue(gate.isArmed)
    }

    @Test
    fun emptySelectionDoesNotArmGate() {
        val gate = PostSleepForegroundReentryGate()
        gate.arm(emptySet())

        assertFalse(gate.isArmed)
        assertFalse(gate.shouldSuppress(emptySet(), isVisible = false, isActuallyForeground = false))
    }
}
