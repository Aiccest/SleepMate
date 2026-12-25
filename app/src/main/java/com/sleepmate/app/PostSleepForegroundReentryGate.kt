package com.sleepmate.app

/**
 * Suppresses another detection cycle after HOME-only sleep handling.
 *
 * The gate is released only after an observed non-foreground state (0 or fake-1)
 * transitions to actual foreground (1). A first snapshot of 1 is only a baseline:
 * it cannot prove that the user re-entered the selected app after the gate was armed.
 */
internal class PostSleepForegroundReentryGate {
    private enum class ObservedState {
        NOT_VISIBLE,
        VISIBLE_NOT_FOREGROUND,
        FOREGROUND
    }

    private var selectedPackages: Set<String>? = null
    private var lastObservedState: ObservedState? = null

    val isArmed: Boolean
        get() = selectedPackages != null

    fun arm(packages: Set<String>) {
        selectedPackages = packages.toSet().takeIf { it.isNotEmpty() }
        lastObservedState = null
    }

    /**
     * Returns true while waiting for a confirmed transition into actual foreground.
     * Both 0→1 and fake-1→1 count; remaining visible or receiving repeated snapshots do not.
     */
    fun shouldSuppress(
        selected: Set<String>,
        isVisible: Boolean,
        isActuallyForeground: Boolean
    ): Boolean {
        val armedPackages = selectedPackages ?: return false
        if (selected != armedPackages) {
            clear()
            return false
        }

        val currentState = when {
            isActuallyForeground -> ObservedState.FOREGROUND
            isVisible -> ObservedState.VISIBLE_NOT_FOREGROUND
            else -> ObservedState.NOT_VISIBLE
        }
        val previousState = lastObservedState
        lastObservedState = currentState

        if (
            previousState != null &&
            previousState != ObservedState.FOREGROUND &&
            currentState == ObservedState.FOREGROUND
        ) {
            clear()
            return false
        }
        return true
    }

    fun clear() {
        selectedPackages = null
        lastObservedState = null
    }
}
