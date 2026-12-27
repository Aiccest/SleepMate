package com.sleepmate.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepConfirmationTriggerTest {
    @Test
    fun concurrentConfirmationSourcesCanAcquireTheTriggerOnlyOnce() {
        val triggered = AtomicBoolean(false)
        val ready = CountDownLatch(32)
        val start = CountDownLatch(1)
        val finished = CountDownLatch(32)
        val successfulAcquisitions = AtomicInteger(0)
        val executor = Executors.newFixedThreadPool(32)

        try {
            repeat(32) {
                executor.execute {
                    ready.countDown()
                    try {
                        start.await()
                        if (tryAcquireSleepConfirmation(triggered)) {
                            successfulAcquisitions.incrementAndGet()
                        }
                    } finally {
                        finished.countDown()
                    }
                }
            }

            assertTrue("Workers did not become ready in time", ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertTrue("Workers did not finish in time", finished.await(5, TimeUnit.SECONDS))

            assertEquals(1, successfulAcquisitions.get())
            assertTrue(triggered.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun triggerCanBeAcquiredAgainAfterThePreviousExecutionReleasesIt() {
        val triggered = AtomicBoolean(false)

        assertTrue(tryAcquireSleepConfirmation(triggered))
        assertTrue(triggered.compareAndSet(true, false))
        assertTrue(tryAcquireSleepConfirmation(triggered))
    }
}
