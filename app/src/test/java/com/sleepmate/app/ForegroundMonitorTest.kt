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
    fun eventDrivenMonitorWaitsForExplicitRefreshAfterSuccessfulPoll() = runBlocking {
        val pollStarted = CompletableDeferred<Unit>()
        var pollCount = 0

        val monitor = ForegroundMonitor(
            scope = this,
            isScreenInteractive = { true },
            currentRefreshGeneration = { 0L },
            refresh = {
                pollCount++
                pollStarted.complete(Unit)
            },
            onUnexpectedFailure = { throw it },
            targetAppForeground = { true },
            onHeartbeat = {},
            onStarted = {},
            onNotStarted = {},
            heartbeatIntervalMs = 10L,
            activePollIntervalMs = 10L,
            idlePollIntervalMs = 50L,
            elapsedRealtime = { 0L },
            eventDriven = true
        )

        try {
            monitor.start()
            withTimeout(1_000L) { pollStarted.await() }
            kotlinx.coroutines.delay(120L)
            assertTrue("successful event-driven monitor must not poll periodically", pollCount == 1)

            monitor.refreshNow()
            withTimeout(1_000L) {
                while (pollCount < 2) kotlinx.coroutines.delay(1L)
            }
            assertTrue(pollCount == 2)
        } finally {
            monitor.stop()
        }
    }


    @Test
    fun eventDrivenMonitorRetriesAfterRefreshFailureAndReturnsToEventDrivenIdle() = runBlocking {
        val firstAttempt = CompletableDeferred<Unit>()
        val retryAttempt = CompletableDeferred<Unit>()
        var attempts = 0
        var failures = 0

        val monitor = ForegroundMonitor(
            scope = this,
            isScreenInteractive = { true },
            currentRefreshGeneration = { 0L },
            refresh = {
                attempts++
                when (attempts) {
                    1 -> {
                        firstAttempt.complete(Unit)
                        throw IllegalStateException("temporary refresh failure")
                    }
                    2 -> retryAttempt.complete(Unit)
                }
            },
            onUnexpectedFailure = { failures++ },
            targetAppForeground = { true },
            onHeartbeat = {},
            onStarted = {},
            onNotStarted = {},
            heartbeatIntervalMs = 60_000L,
            activePollIntervalMs = 60_000L,
            idlePollIntervalMs = 40L,
            elapsedRealtime = { 0L },
            eventDriven = true
        )

        try {
            monitor.start()
            withTimeout(1_000L) { firstAttempt.await() }
            withTimeout(1_000L) { retryAttempt.await() }
            assertTrue("failure should be reported once", failures == 1)

            kotlinx.coroutines.delay(120L)
            assertTrue("successful retry should return to event-driven idle", attempts == 2)

            monitor.refreshNow()
            withTimeout(1_000L) {
                while (attempts < 3) kotlinx.coroutines.delay(1L)
            }
            assertTrue(attempts == 3)
        } finally {
            monitor.stop()
        }
    }

    @Test
    fun stopDuringPendingRefreshPreventsOldScreenSessionFromPollingAfterRestart() = runBlocking {
        var screenInteractive = true
        var pollCount = 0
        val firstPollStarted = CompletableDeferred<Unit>()
        val finishFirstPoll = CompletableDeferred<Unit>()
        val restartedPoll = CompletableDeferred<Unit>()

        val monitor = ForegroundMonitor(
            scope = this,
            isScreenInteractive = { screenInteractive },
            currentRefreshGeneration = { 0L },
            refresh = {
                pollCount++
                when (pollCount) {
                    1 -> {
                        firstPollStarted.complete(Unit)
                        finishFirstPoll.await()
                    }
                    2 -> restartedPoll.complete(Unit)
                }
            },
            onUnexpectedFailure = { throw it },
            targetAppForeground = { true },
            onHeartbeat = {},
            onStarted = {},
            onNotStarted = {},
            heartbeatIntervalMs = 60_000L,
            activePollIntervalMs = 60_000L,
            idlePollIntervalMs = 60_000L,
            elapsedRealtime = { 0L },
            eventDriven = true
        )

        try {
            monitor.start()
            withTimeout(1_000L) { firstPollStarted.await() }
            monitor.refreshNow()
            screenInteractive = false
            monitor.stop()
            finishFirstPoll.complete(Unit)

            kotlinx.coroutines.delay(50L)
            assertTrue("stopped screen session must not continue polling", pollCount == 1)

            screenInteractive = true
            monitor.start()
            withTimeout(1_000L) { restartedPoll.await() }
            assertTrue(pollCount == 2)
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
