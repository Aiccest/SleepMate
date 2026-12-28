package com.sleepmate.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundMonitorTest {
    @Test
    fun refreshRequestedDuringPollRunsImmediatelyAfterCurrentPollCompletes() = runBlocking {
        val firstPollStarted = CompletableDeferred<Unit>()
        val finishFirstPoll = CompletableDeferred<Unit>()
        val secondPollStarted = CompletableDeferred<Unit>()
        var pollCount = 0

        val monitor = ForegroundMonitor(
            scope = this,
            isScreenInteractive = { true },
            currentRefreshGeneration = { 0L },
            refresh = {
                pollCount++
                when (pollCount) {
                    1 -> {
                        firstPollStarted.complete(Unit)
                        finishFirstPoll.await()
                    }
                    2 -> secondPollStarted.complete(Unit)
                }
            },
            onUnexpectedFailure = { throw it },
            targetAppForeground = { null },
            onHeartbeat = {},
            onStarted = {},
            onNotStarted = {},
            heartbeatIntervalMs = 60_000L,
            activePollIntervalMs = 60_000L,
            idlePollIntervalMs = 60_000L,
            elapsedRealtime = { 0L }
        )

        monitor.start()
        try {
            withTimeout(1_000L) { firstPollStarted.await() }
            monitor.refreshNow()
            finishFirstPoll.complete(Unit)
            withTimeout(1_000L) { secondPollStarted.await() }
            assertTrue(pollCount >= 2)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun refreshNowStartsMonitorWhenItIsNotRunning() = runBlocking {
        val firstPollStarted = CompletableDeferred<Unit>()
        val monitor = ForegroundMonitor(
            scope = this,
            isScreenInteractive = { true },
            currentRefreshGeneration = { 0L },
            refresh = { firstPollStarted.complete(Unit) },
            onUnexpectedFailure = { throw it },
            targetAppForeground = { null },
            onHeartbeat = {},
            onStarted = {},
            onNotStarted = {},
            heartbeatIntervalMs = 60_000L,
            activePollIntervalMs = 60_000L,
            idlePollIntervalMs = 60_000L,
            elapsedRealtime = { 0L }
        )

        try {
            monitor.refreshNow()
            withTimeout(1_000L) { firstPollStarted.await() }
        } finally {
            monitor.stop()
        }
    }
}
