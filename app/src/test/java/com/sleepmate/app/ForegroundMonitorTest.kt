package com.sleepmate.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ForegroundMonitorTest {
    @Test
    fun startDoesNotCreateJobWhenScreenIsOff() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var notStartedCalls = 0
        var refreshCalls = 0
        val monitor = createMonitor(
            scope = scope,
            screenInteractive = false,
            refresh = { refreshCalls++ },
            onNotStarted = { notStartedCalls++ }
        )

        try {
            monitor.start()

            assertFalse(monitor.isActive)
            assertFalse(monitor.hasJob)
            assertEquals(1, notStartedCalls)
            assertEquals(0, refreshCalls)
        } finally {
            monitor.stop()
            scope.cancel()
        }
    }

    @Test
    fun repeatedStartDoesNotDuplicatePollingAndStopCancelsCurrentJob() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val refreshStarted = CompletableDeferred<Unit>()
        val holdRefresh = CompletableDeferred<Unit>()
        val refreshCalls = AtomicInteger()
        val monitor = createMonitor(
            scope = scope,
            refresh = {
                refreshCalls.incrementAndGet()
                refreshStarted.complete(Unit)
                holdRefresh.await()
            }
        )

        try {
            monitor.start()
            withTimeout(TEST_TIMEOUT_MS) { refreshStarted.await() }

            monitor.start()

            assertTrue(monitor.isActive)
            assertTrue(monitor.hasJob)
            assertEquals(1, refreshCalls.get())

            monitor.stop()

            assertFalse(monitor.isActive)
            assertFalse(monitor.hasJob)
        } finally {
            monitor.stop()
            scope.cancel()
        }
    }

    @Test
    fun unexpectedRefreshExceptionIsReportedAndPollingCanRecover() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val failureReported = CompletableDeferred<Exception>()
        val recovered = CompletableDeferred<Unit>()
        val refreshCalls = AtomicInteger()
        val expected = IllegalStateException("test refresh failure")
        val monitor = createMonitor(
            scope = scope,
            refresh = {
                if (refreshCalls.incrementAndGet() == 1) throw expected
                recovered.complete(Unit)
            },
            onUnexpectedFailure = { failureReported.complete(it) }
        )

        try {
            monitor.start()

            assertTrue(withTimeout(TEST_TIMEOUT_MS) { failureReported.await() } === expected)
            withTimeout(TEST_TIMEOUT_MS) { recovered.await() }
            assertTrue(monitor.isActive)
            assertTrue(refreshCalls.get() >= 2)
        } finally {
            monitor.stop()
            scope.cancel()
        }
    }

    private fun createMonitor(
        scope: CoroutineScope,
        screenInteractive: Boolean = true,
        refresh: suspend () -> Unit,
        onUnexpectedFailure: (Exception) -> Unit = {},
        onNotStarted: () -> Unit = {}
    ): ForegroundMonitor = ForegroundMonitor(
        scope = scope,
        isScreenInteractive = { screenInteractive },
        currentRefreshGeneration = { 0L },
        refresh = refresh,
        onUnexpectedFailure = onUnexpectedFailure,
        targetAppForeground = { true },
        onHeartbeat = {},
        onStarted = {},
        onNotStarted = onNotStarted,
        heartbeatIntervalMs = Long.MAX_VALUE,
        activePollIntervalMs = TEST_POLL_INTERVAL_MS,
        idlePollIntervalMs = TEST_POLL_INTERVAL_MS,
        elapsedRealtime = { 100L }
    )

    private companion object {
        const val TEST_TIMEOUT_MS = 5_000L
        const val TEST_POLL_INTERVAL_MS = 10L
    }
}
