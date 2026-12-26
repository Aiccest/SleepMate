package com.sleepmate.app

/**
 * Prevents an immediate repeat after HOME-only sleep handling.
 *
 * The gate ends as soon as the selected app is no longer visible: normal
 * foreground monitoring then owns subsequent leave/re-entry transitions.
 * If the app remains visible in split-screen or a floating window, the gate
 * stays armed until it becomes the actual foreground app.
 */
internal class PostSleepForegroundReentryGate {
    private enum class ObservedState {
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
     * Returns true only while the post-sleep pause is still applicable.
     * Leaving visibility returns control to the normal foreground state flow;
     * visible-not-foreground → foreground also releases the gate.
     */
    fun shouldSuppress(
        selected: Set<String>,
        isVisible: Boolean?,
        isActuallyForeground: Boolean?
    ): Boolean {
        val armedPackages = selectedPackages ?: return false
        if (selected != armedPackages) {
            clear()
            return false
        }

        if (isVisible == null || isActuallyForeground == null) return true
        if (!isVisible) {
            clear()
            return false
        }
        if (isActuallyForeground == null) return true

        val currentState = if (isActuallyForeground) {
            ObservedState.FOREGROUND
        } else {
            ObservedState.VISIBLE_NOT_FOREGROUND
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
