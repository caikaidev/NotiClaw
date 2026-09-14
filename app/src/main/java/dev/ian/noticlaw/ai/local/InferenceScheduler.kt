package dev.ian.noticlaw.ai.local

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

class InferenceScheduler(
    private val timeoutMillis: Long = 8_000
) {
    private val mutex = Mutex()

    suspend fun <T> run(block: suspend () -> T): Result<T> = runCatching {
        withTimeout(timeoutMillis) {
            mutex.withLock {
                block()
            }
        }
    }
}
