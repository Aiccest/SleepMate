package com.sleepmate.app

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the foreground polling coroutine without owning foreground-state policy.
 *
 * UsageEvents reads, replay/reduction, UNKNOWN handling, notification publication,
 * and detection transitions remain with the Service. This boundary deliberately
 * extracts scheduling only, so the first refactor does not alter those decisions.
 */
internal class ForegroundMonitor(
    private val scope: CoroutineScope,
    private val isScreenInteractive: () -> Boolean,
    private val currentRefreshGeneration: () -> Long,
    private val refresh: suspend () -> Unit,
    private val onUnexpectedFailure: (Exception) -> Unit,
    private val targetAppForeground: () -> Boolean?,
    private val onHeartbeat: () -> Unit,
    private val onStarted: () -> Unit,
    private val onNotStarted: () -> Unit,
    private val heartbeatIntervalMs: Long,
    private val activePollIntervalMs: Long,
    private val idlePollIntervalMs: Long,
    private val elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private var job: Job? = null
    private var lastHeartbeatAtElapsedMs = 0L

    val isActive: Boolean
        get() = job?.isActive == true

    val hasJob: Boolean
        get() = job != null

    fun start() {
        if (!isScreenInteractive()) {
            onNotStarted()
            return
        }
        if (isActive) return

        lastHeartbeatAtElapsedMs = elapsedRealtime()
        job = scope.launch {
            while (isActive) {
                val refreshGeneration = currentRefreshGeneration()
                try {
                    refresh()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // A newer refresh may have superseded this poll while it was
                    // waiting for the foreground mutex. Its failure is no longer
                    // authoritative and must not publish an unknown state.
                    if (!isScreenInteractive() || refreshGeneration != currentRefreshGeneration()) {
                        continue
                    }
                    onUnexpectedFailure(error)
                }

                val now = SystemClock.elapsedRealtime()
                if (now - lastHeartbeatAtElapsedMs >= heartbeatIntervalMs) {
                    lastHeartbeatAtElapsedMs = now
                    onHeartbeat()
                }
                delay(
                    if (targetAppForeground() == true) {
                        activePollIntervalMs
                    } else {
                        idlePollIntervalMs
                    }
                )
            }
        }

        // Preserve the asynchronous startup diagnostic and its ordering relative
        // to the first foreground query.
        scope.launch(Dispatchers.IO) {
            onStarted()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
