package dev.ian.noticlaw.ai.local

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serializes inference requests with separate budgets for queueing and execution.
 *
 * The queue wait uses a short, strictly enforced timeout: [Mutex.lock] suspends at a
 * cancellation point, so a queued request fails fast instead of burning the whole
 * business timeout while a stuck inference holds the lock.
 *
 * The inference timeout covers only the model call itself. Native inference does not
 * always honor coroutine cancellation promptly, so a timeout here can be delivered
 * late; callers should treat [kotlinx.coroutines.TimeoutCancellationException] as a
 * signal that the engine may need to be reset before the next request.
 */
class InferenceScheduler(
    private val queueTimeoutMillis: Long = QUEUE_TIMEOUT_MILLIS,
    private val inferenceTimeoutMillis: Long = BUSINESS_TIMEOUT_MILLIS
) {
    private val mutex = Mutex()

    class QueueTimeoutException(timeoutMillis: Long) : Exception(
        "Inference queue stayed busy for $timeoutMillis ms; the request was skipped."
    )

    companion object {
        const val QUEUE_TIMEOUT_MILLIS = 5_000L
        const val BUSINESS_TIMEOUT_MILLIS = 30_000L
    }

    val inferenceTimeout: Long
        get() = inferenceTimeoutMillis

    /** [queueTimeout] lets background work wait longer for the slot than a live notification. */
    suspend fun <T> run(
        queueTimeout: Long = queueTimeoutMillis,
        inferenceTimeout: Long = inferenceTimeoutMillis,
        block: suspend () -> T
    ): Result<T> {
        val acquired = withTimeoutOrNull(queueTimeout) {
            mutex.lock()
            true
        } ?: false
        if (!acquired) {
            return Result.failure(QueueTimeoutException(queueTimeout))
        }
        return try {
            runCatching { withTimeout(inferenceTimeout) { block() } }
        } finally {
            mutex.unlock()
        }
    }
}
