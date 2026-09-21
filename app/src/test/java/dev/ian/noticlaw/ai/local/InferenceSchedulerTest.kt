package dev.ian.noticlaw.ai.local

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceSchedulerTest {
    @Test
    fun runReturnsBlockResult() = runTest {
        val scheduler = InferenceScheduler()

        val result = scheduler.run { "ok" }

        assertEquals("ok", result.getOrNull())
    }

    @Test
    fun queuedRequestFailsFastWhileInferenceHoldsLock() = runTest {
        val scheduler = InferenceScheduler(
            queueTimeoutMillis = 1_000,
            inferenceTimeoutMillis = 60_000
        )
        val first = async {
            scheduler.run {
                delay(60_000)
                "slow"
            }
        }
        @OptIn(ExperimentalCoroutinesApi::class)
        runCurrent()
        // First request now holds the lock inside a 60s inference budget.

        val second = scheduler.run { "fast" }

        val failure = second.exceptionOrNull()
        assertTrue(failure is InferenceScheduler.QueueTimeoutException)
        assertEquals(
            "Inference queue stayed busy for 1000 ms; the request was skipped.",
            failure?.message
        )
        first.cancel()
    }

    @Test
    fun inferenceBeyondBudgetFailsWithTimeout() = runTest {
        val scheduler = InferenceScheduler(
            queueTimeoutMillis = 1_000,
            inferenceTimeoutMillis = 2_000
        )

        val result = scheduler.run {
            delay(10_000)
            "late"
        }

        assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
    }

    @Test
    fun lockIsReleasedAfterFailure() = runTest {
        val scheduler = InferenceScheduler(
            queueTimeoutMillis = 1_000,
            inferenceTimeoutMillis = 2_000
        )

        scheduler.run { error("boom") }
        val result = scheduler.run { "recovered" }

        assertEquals("recovered", result.getOrNull())
    }
}
