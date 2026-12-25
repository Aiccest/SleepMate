package com.sleepmate.app

/**
 * Suppresses another detection cycle after HOME-only sleep handling until the
 * selected app is actually foreground again. Mere split-screen/window visibility
 * must not release this gate.
 */
internal class PostSleepForegroundReentryGate {
    private var selectedPackages: Set<String>? = null

    val isArmed: Boolean
        get() = selectedPackages != null

    fun arm(packages: Set<String>) {
        selectedPackages = packages.toSet().takeIf { it.isNotEmpty() }
    }

    /**
     * Returns true while the same selected-app set is not actually foreground.
     * A changed selection starts a new monitoring target and clears the old gate.
     */
    fun shouldSuppress(selected: Set<String>, isActuallyForeground: Boolean): Boolean {
        val armedPackages = selectedPackages ?: return false
        if (selected != armedPackages || isActuallyForeground) {
            selectedPackages = null
            return false
        }
        return true
    }

    fun clear() {
        selectedPackages = null
    }
}
