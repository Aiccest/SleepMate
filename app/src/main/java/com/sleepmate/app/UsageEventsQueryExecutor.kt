package com.sleepmate.app

import java.util.concurrent.CancellationException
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
 * interruption. A long-stuck worker can be quarantined once another worker is
 * installed, while at most one abandoned query is allowed to remain in flight.
 */
internal class UsageEventsQueryExecutor<T>(
    private val executorFactory: () -> ExecutorService = {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SleepMate-UsageEvents").apply { isDaemon = true }
        }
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
    private var executor = executorFactory()
    private var inFlight = false
    private var inFlightStartedAtNanos = 0L
    private var activeQueryStarted = false
    private var activeQueryId = 0L
    private var abandonedQueries = 0
    private var closed = false

    fun execute(timeoutMs: Long, query: () -> T): Outcome<T> {
        require(timeoutMs > 0L)
        val queryId: Long
        var queryCompleted = false
        val future: Future<T> = synchronized(lock) {
            if (closed) return Outcome.Closed
            if (inFlight) return Outcome.Busy
            inFlight = true
            inFlightStartedAtNanos = System.nanoTime()
            activeQueryStarted = false
            queryId = ++activeQueryId
            try {
                executor.submit<T> {
                    var started = false
                    try {
                        val shouldRun = synchronized(lock) {
                            if (activeQueryId == queryId) {
                                activeQueryStarted = true
                                started = true
                                true
                            } else {
                                false
                            }
                        }
                        if (!shouldRun) throw CancellationException("UsageEvents query was superseded")
                        query()
                    } finally {
                        synchronized(lock) {
                            if (activeQueryId == queryId) {
                                // Record completion before releasing the slot. A new query may
                                // start before this FutureTask publishes its result to get().
                                queryCompleted = true
                                inFlight = false
                                inFlightStartedAtNanos = 0L
                                activeQueryStarted = false
                            } else if (started) {
                                abandonedQueries = (abandonedQueries - 1).coerceAtLeast(0)
                            }
                        }
                    }
                }
            } catch (error: RejectedExecutionException) {
                inFlight = false
                inFlightStartedAtNanos = 0L
                activeQueryStarted = false
                return Outcome.Closed
            } catch (error: Exception) {
                inFlight = false
                inFlightStartedAtNanos = 0L
                activeQueryStarted = false
                return Outcome.Failed(error)
            }
        }

        return try {
            val value = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            synchronized(lock) {
                when {
                    closed -> Outcome.Closed
                    !queryCompleted -> Outcome.TimedOut
                    else -> Outcome.Success(value)
                }
            }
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

    /**
     * Replace a worker only after a sustained hang. The old Binder call may ignore
     * interruption, so never abandon a second worker while the first abandoned
     * query is still running.
     */
    fun recoverIfStuck(minimumStuckMs: Long): Boolean {
        require(minimumStuckMs > 0L)
        synchronized(lock) {
            if (closed || !inFlight || abandonedQueries > 0) return false
            val stuckForNanos = System.nanoTime() - inFlightStartedAtNanos
            if (stuckForNanos < TimeUnit.MILLISECONDS.toNanos(minimumStuckMs)) return false
            val replacement = try {
                executorFactory()
            } catch (_: Exception) {
                return false
            }
            val abandonedExecutor = executor
            executor = replacement
            if (activeQueryStarted) abandonedQueries += 1
            inFlight = false
            inFlightStartedAtNanos = 0L
            activeQueryStarted = false
            activeQueryId += 1L
            abandonedExecutor.shutdownNow()
            return true
        }
    }

    internal fun isBusyForTest(): Boolean = synchronized(lock) { inFlight }

    override fun close() {
        val currentExecutor = synchronized(lock) {
            if (closed) return
            closed = true
            executor
        }
        // This requests interruption; it cannot guarantee termination of Binder.
        currentExecutor.shutdownNow()
    }
}

internal data class UsageEventSnapshot(
    val timestamp: Long,
    val eventType: Int,
    val packageName: String,
    val className: String?
)
/** One UsageEvents worker budget for the whole app process, across Service recreation. */
internal object ProcessUsageEventsQueryExecutor {
    val instance = UsageEventsQueryExecutor<List<UsageEventSnapshot>?>()
}
