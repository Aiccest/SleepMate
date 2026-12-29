package com.sleepmate.app

/**
 * Tracks one continuous interactive-screen session using the monotonic clock.
 * Repeated SCREEN_ON signals do not restart the session; SCREEN_OFF resets it.
 */
internal class ScreenOnSessionTracker(
    private val elapsedRealtime: () -> Long
) {
    private var startedAtElapsedMs: Long? = null

    val isTracking: Boolean
        get() = startedAtElapsedMs != null

    fun start(): Long {
        if (startedAtElapsedMs == null) {
            startedAtElapsedMs = elapsedRealtime()
        }
        return elapsedDurationMs()
    }

    fun reset() {
        startedAtElapsedMs = null
    }

    fun elapsedDurationMs(): Long {
        val startedAt = startedAtElapsedMs ?: return 0L
        return (elapsedRealtime() - startedAt).coerceAtLeast(0L)
    }
}
