package com.sleepmate.app

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns screen-session reconciliation scheduling without owning detection policy.
 * Successful refreshes wait for explicit lifecycle events; failures get a bounded retry.
 */
internal class ForegroundMonitor(
    private val scope: CoroutineScope,
    private val isScreenInteractive: () -> Boolean,
    private val refresh: suspend () -> Unit,
    private val onUnexpectedFailure: (Exception) -> Unit,
    private val onStarted: () -> Unit,
    private val onNotStarted: () -> Unit,
    private val retryIntervalMs: Long,
    private val elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() }
) {
    private var job: Job? = null
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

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

        job = scope.launch {
            while (isActive) {
                var refreshFailed = false
                try {
                    refresh()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (!isScreenInteractive()) continue
                    onUnexpectedFailure(error)
                    refreshFailed = true
                }

                if (refreshFailed) {
                    // Retry only after a failure; successful whole-device refreshes
                    // are driven exclusively by service/screen/unlock events.
                    withTimeoutOrNull(retryIntervalMs) {
                        refreshRequests.receive()
                    }
                } else {
                    refreshRequests.receive()
                }
            }
        }

        // Preserve the asynchronous startup diagnostic.
        scope.launch(Dispatchers.IO) {
            onStarted()
        }
    }

    /** Run a fresh refresh now, or queue it behind the current refresh. */
    fun refreshNow() {
        if (!isScreenInteractive()) {
            onNotStarted()
            return
        }
        if (!isActive) {
            start()
            return
        }
        refreshRequests.trySend(Unit)
    }

    fun stop() {
        job?.cancel()
        job = null
        while (refreshRequests.tryReceive().isSuccess) {
            // Discard requests from the screen session that just ended.
        }
    }
}
