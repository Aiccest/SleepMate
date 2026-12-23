package com.sleepmate.app

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs blocking UsageStats reads on one dedicated worker.
 *
 * A timed-out caller does not cancel the underlying task: Binder calls may ignore
 * interruption. The worker remains occupied until the task really returns, so a
 * stuck query cannot cause an unbounded queue of replacement queries.
 */
internal class UsageEventsQueryExecutor<T>(
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SleepMate-UsageEvents").apply { isDaemon = true }
    }
) : AutoCloseable {
    sealed class Outcome<out T> {
        data class Success<T>(val value: T) : Outcome<T>()
        data object TimedOut : Outcome<Nothing>()
        data class Failed(val error: Throwable) : Outcome<Nothing>()
        data object Busy : Outcome<Nothing>()
        data object Closed : Outcome<Nothing>()
    }

    private val lock = Any()
    private var inFlight = false
    private var closed = false

    fun execute(timeoutMs: Long, query: () -> T): Outcome<T> {
        require(timeoutMs > 0L)
        val future: Future<T> = synchronized(lock) {
            if (closed) return Outcome.Closed
            if (inFlight) return Outcome.Busy
            inFlight = true
            try {
                executor.submit<T> {
                    try {
                        query()
                    } finally {
                        synchronized(lock) {
                            inFlight = false
                        }
                    }
                }
            } catch (error: RejectedExecutionException) {
                inFlight = false
                return Outcome.Closed
            } catch (error: Exception) {
                inFlight = false
                return Outcome.Failed(error)
            }
        }

        return try {
            Outcome.Success(future.get(timeoutMs, TimeUnit.MILLISECONDS))
        } catch (_: TimeoutException) {
            // Deliberately do not cancel: Future cancellation can report completion
            // while a synchronous Binder call is still executing underneath.
            Outcome.TimedOut
        } catch (error: ExecutionException) {
            Outcome.Failed(error.cause ?: error)
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            Outcome.Failed(error)
        }
    }

    internal fun isBusyForTest(): Boolean = synchronized(lock) { inFlight }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        // This requests interruption; it cannot guarantee termination of Binder.
        executor.shutdownNow()
    }
}

internal data class UsageEventSnapshot(
    val timestamp: Long,
    val eventType: Int,
    val packageName: String,
    val className: String?
)
