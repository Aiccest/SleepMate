package com.sleepmate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.RunnableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class UsageEventsQueryExecutorTest {
    @Test fun returnsCompletedQuery() {
        val executor = UsageEventsQueryExecutor<Int>()
        try {
            assertEquals(
                UsageEventsQueryExecutor.Outcome.Success(42),
                executor.execute(1_000) { 42 }
            )
            assertFalse(executor.isBusyForTest())
        } finally {
            executor.close()
        }
    }


    @Test fun completedQueryRemainsSuccessfulWhenNextQueryStartsBeforeCallerReadsResult() {
        lateinit var executor: UsageEventsQueryExecutor<Int>
        val callbackUsed = AtomicBoolean(false)
        executor = UsageEventsQueryExecutor {
            object : AbstractExecutorService() {
                private val delegate = Executors.newSingleThreadExecutor()

                override fun execute(command: Runnable) = delegate.execute(command)
                override fun shutdown() = delegate.shutdown()
                override fun shutdownNow(): MutableList<Runnable> = delegate.shutdownNow()
                override fun isShutdown(): Boolean = delegate.isShutdown
                override fun isTerminated(): Boolean = delegate.isTerminated
                override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean =
                    delegate.awaitTermination(timeout, unit)

                override fun <V> newTaskFor(callable: Callable<V>): RunnableFuture<V> =
                    object : FutureTask<V>(callable) {
                        override fun get(timeout: Long, unit: TimeUnit): V {
                            val value = super.get(timeout, unit)
                            if (callbackUsed.compareAndSet(false, true)) {
                                // The first worker has cleared inFlight, but its caller
                                // has not yet returned from Future.get().
                                assertEquals(
                                    UsageEventsQueryExecutor.Outcome.Success(9),
                                    executor.execute(1_000) { 9 }
                                )
                            }
                            return value
                        }
                    }
            }
        }

        try {
            assertEquals(
                UsageEventsQueryExecutor.Outcome.Success(42),
                executor.execute(1_000) { 42 }
            )
            assertFalse(executor.isBusyForTest())
        } finally {
            executor.close()
        }
    }

    @Test fun timeoutKeepsUnderlyingQueryInFlightAndRejectsAnother() {
        val executor = UsageEventsQueryExecutor<Int>()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            assertEquals(
                UsageEventsQueryExecutor.Outcome.TimedOut,
                executor.execute(30) {
                    started.countDown()
                    release.await()
                    7
                }
            )
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(executor.isBusyForTest())
            assertEquals(
                UsageEventsQueryExecutor.Outcome.Busy,
                executor.execute(1_000) { 9 }
            )
            release.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
            while (executor.isBusyForTest() && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertFalse(executor.isBusyForTest())
            assertEquals(
                UsageEventsQueryExecutor.Outcome.Success(9),
                executor.execute(1_000) { 9 }
            )
        } finally {
            release.countDown()
            executor.close()
        }
    }

    @Test fun stuckQueryCanBeReplacedButOnlyOneAbandonedQueryIsAllowed() {
        val executor = UsageEventsQueryExecutor<Int>()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondRelease = CountDownLatch(1)
        try {
            assertEquals(
                UsageEventsQueryExecutor.Outcome.TimedOut,
                executor.execute(20) {
                    started.countDown()
                    while (release.count > 0L) {
                        try {
                            release.await()
                        } catch (_: InterruptedException) {
                            // Simulate a Binder call that ignores worker interruption.
                        }
                    }
                    7
                }
            )
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertTrue(executor.recoverIfStuck(1))
            assertFalse(executor.isBusyForTest())
            assertEquals(
                UsageEventsQueryExecutor.Outcome.Success(9),
                executor.execute(1_000) { 9 }
            )

            val secondStarted = CountDownLatch(1)
            assertEquals(
                UsageEventsQueryExecutor.Outcome.TimedOut,
                executor.execute(20) {
                    secondStarted.countDown()
                    while (secondRelease.count > 0L) {
                        try {
                            secondRelease.await()
                        } catch (_: InterruptedException) {
                            // Keep the second worker blocked as well.
                        }
                    }
                    11
                }
            )
            assertTrue(secondStarted.await(1, TimeUnit.SECONDS))
            // The first abandoned query is still blocked, so another worker
            // must not be abandoned and replaced.
            assertFalse(executor.recoverIfStuck(1))
            secondRelease.countDown()
        } finally {
            release.countDown()
            secondRelease.countDown()
            executor.close()
        }
    }

    @Test fun closeRejectsNewQueries() {
        val executor = UsageEventsQueryExecutor<Int>()
        executor.close()
        assertEquals(
            UsageEventsQueryExecutor.Outcome.Closed,
            executor.execute(1_000) { 1 }
        )
    }
    @Test fun processExecutorIsSharedAcrossServiceLifetimes() {
        val firstServiceExecutor = ProcessUsageEventsQueryExecutor.instance
        val recreatedServiceExecutor = ProcessUsageEventsQueryExecutor.instance
        assertSame(firstServiceExecutor, recreatedServiceExecutor)
    }

}
