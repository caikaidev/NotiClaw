package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.RuleDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Notification whose model verdict was skipped on the hot path. */
data class DeferredModelRequest(
    val auditId: Long,
    val notification: NormalizedNotification,
    val rules: AnalysisRules
)

/**
 * Runs model analysis for notifications that were already handled by rules, one at a
 * time and off the notification path, so a cold model never holds up forwarding.
 *
 * It waits for the model to load first, then gets a longer queue budget than live
 * notifications. The inference timeout stays the same; on timeout or failure the
 * reported decision keeps the rule result with the reason recorded. Requests beyond
 * [capacity] drop the oldest one, which then simply keeps its rule result.
 */
class DeferredModelAnalyzer(
    scope: CoroutineScope,
    private val analyzer: NotificationAnalyzer,
    private val scheduler: InferenceScheduler,
    private val merger: DecisionMerger = DecisionMerger(),
    private val warmUp: suspend () -> Boolean = { true },
    private val onInferenceTimeout: () -> Unit = {},
    private val warmUpTimeoutMillis: Long = WARM_UP_TIMEOUT_MILLIS,
    private val queueTimeoutMillis: Long = QUEUE_TIMEOUT_MILLIS,
    capacity: Int = DEFAULT_CAPACITY
) {
    private class Pending(
        val request: DeferredModelRequest,
        val onDecision: suspend (NotificationDecision) -> Unit
    )

    private val pending = Channel<Pending>(
        capacity = capacity,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { dropped ->
            Timber.w("event=deferred_model_dropped auditId=%d", dropped.request.auditId)
        }
    )

    init {
        scope.launch {
            for (item in pending) {
                val decision = analyze(item.request)
                try {
                    item.onDecision(decision)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    Timber.w(failure, "event=deferred_model_apply_failed auditId=%d", item.request.auditId)
                }
            }
        }
    }

    fun submit(request: DeferredModelRequest, onDecision: suspend (NotificationDecision) -> Unit) {
        pending.trySend(Pending(request, onDecision))
        Timber.i("event=deferred_model_queued auditId=%d key=%s", request.auditId, request.notification.key)
    }

    internal suspend fun analyze(request: DeferredModelRequest): NotificationDecision {
        val notification = request.notification
        val loaded = withTimeoutOrNull(warmUpTimeoutMillis) {
            try {
                warmUp()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=deferred_model_warm_up_failed")
                false
            }
        } ?: false
        if (!loaded) {
            Timber.w("event=deferred_model_unavailable auditId=%d", request.auditId)
            return merger.merge(
                notification,
                RuleDecision.NoMatch,
                Result.failure(IllegalStateException(MODEL_UNAVAILABLE_REASON))
            )
        }

        var modelDurationMillis: Long? = null
        val result = scheduler.run(queueTimeout = queueTimeoutMillis) {
            val startedAt = System.nanoTime()
            try {
                analyzer.analyze(notification, request.rules)
            } finally {
                modelDurationMillis = (System.nanoTime() - startedAt) / 1_000_000L
            }
        }
        val timedOut = result.exceptionOrNull() is TimeoutCancellationException
        if (timedOut) onInferenceTimeout()
        val merged = merger.merge(notification, RuleDecision.NoMatch, result)
            .copy(modelDurationMillis = modelDurationMillis)
        Timber.i(
            "event=deferred_model_completed auditId=%d priority=%s source=%s durationMs=%d timedOut=%s",
            request.auditId,
            merged.priority,
            merged.source,
            modelDurationMillis ?: -1L,
            timedOut
        )
        return if (timedOut) {
            merged.copy(fallbackReason = DecisionMerger.modelTimeoutReason(scheduler.inferenceTimeout))
        } else {
            merged
        }
    }

    companion object {
        const val WARM_UP_TIMEOUT_MILLIS = 120_000L
        const val QUEUE_TIMEOUT_MILLIS = 120_000L
        const val DEFAULT_CAPACITY = 16
        const val MODEL_UNAVAILABLE_REASON = "Local model could not be loaded; kept the rule result."
    }
}
