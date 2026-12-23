package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UsageEventsQueuedWorkerRecoveryTest {
    @Test
    fun replacingWorkerBeforeQueuedQueryStartsDoesNotConsumeAbandonedQueryAllowance() {
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        var factoryCalls = 0
        val executor = UsageEventsQueryExecutor<Int> {
            factoryCalls += 1
            Executors.newSingleThreadExecutor().also { worker ->
                if (factoryCalls == 1) {
                    worker.submit {
                        blockerStarted.countDown()
                        while (releaseBlocker.count > 0L) {
                            try {
                                releaseBlocker.await()
                            } catch (_: InterruptedException) {
                                // Simulate a worker task that does not promptly stop.
                            }
                        }
                    }
                }
            }
        }
        val secondQueryStarted = CountDownLatch(1)
        val releaseSecondQuery = CountDownLatch(1)
        try {
            assertTrue(blockerStarted.await(1, TimeUnit.SECONDS))

            // The first query is submitted but remains queued behind the blocker.
            assertEquals(
                UsageEventsQueryExecutor.Outcome.TimedOut,
                executor.execute(25) { 1 }
            )
            Thread.sleep(5)
            assertTrue(executor.recoverIfStuck(1))

            // The replacement worker runs a genuinely started query that times out.
            assertEquals(
                UsageEventsQueryExecutor.Outcome.TimedOut,
                executor.execute(25) {
                    secondQueryStarted.countDown()
                    while (releaseSecondQuery.count > 0L) {
                        try {
                            releaseSecondQuery.await()
                        } catch (_: InterruptedException) {
                            // Simulate a Binder query ignoring interruption.
                        }
                    }
                    2
                }
            )
            assertTrue(secondQueryStarted.await(1, TimeUnit.SECONDS))

            // This must still be recoverable: the superseded queued task never
            // entered query(), so it must not count as an abandoned Binder call.
            assertTrue(executor.recoverIfStuck(1))
        } finally {
            releaseBlocker.countDown()
            releaseSecondQuery.countDown()
            executor.close()
        }
    }
}
