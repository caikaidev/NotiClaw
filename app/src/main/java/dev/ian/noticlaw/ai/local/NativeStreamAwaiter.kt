package dev.ian.noticlaw.ai.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Bridges a LiteRT-LM native streaming call (callback API) to a coroutine without ever
 * letting the caller free the native conversation/session while generation still runs.
 *
 * LiteRT-LM's own `Flow` wrapper only closes its channel when the collector is cancelled;
 * it does not stop the native worker. Closing the `Conversation` right after a timeout then
 * deletes native state that the worker thread is still writing to, which aborts the process
 * (SIGSEGV). Here a cancellation first asks native code to stop, then waits (bounded and
 * non-cancellable) for the native `onDone`/`onError` before rethrowing.
 */
internal object NativeStreamAwaiter {
    const val DEFAULT_CANCEL_GRACE_MILLIS = 8_000L

    /**
     * Starts native work via [start], which must invoke the supplied callback exactly once
     * when native generation finishes (null on success, the failure otherwise).
     *
     * On coroutine cancellation, [cancelNative] is invoked and the call waits up to
     * [cancelGraceMillis] for the native completion. If native work is still running after
     * that, [onNativeStillRunning] receives a [Job] that completes when it finally stops, so
     * the owner can defer freeing native handles until then.
     */
    suspend fun await(
        start: (onFinished: (Throwable?) -> Unit) -> Unit,
        cancelNative: () -> Unit,
        cancelGraceMillis: Long = DEFAULT_CANCEL_GRACE_MILLIS,
        onNativeStillRunning: (Job) -> Unit
    ) {
        val finished = CompletableDeferred<Throwable?>()
        start { error -> finished.complete(error) }
        val error = try {
            finished.await()
        } catch (cancellation: CancellationException) {
            runCatching(cancelNative)
            val stopped = withContext(NonCancellable) {
                withTimeoutOrNull(cancelGraceMillis) {
                    finished.join()
                    true
                } ?: false
            }
            if (!stopped) {
                onNativeStillRunning(finished)
            }
            throw cancellation
        }
        if (error != null) throw error
    }
}
