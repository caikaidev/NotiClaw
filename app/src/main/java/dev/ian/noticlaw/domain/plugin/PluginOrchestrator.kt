package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout

/**
 * Executes notification plugins across three deterministic stages:
 * 1. ENRICH (serial, priority order, fail-open)
 * 2. DECISION (serial, priority order, optional short-circuit, conflict-resolved)
 * 3. POST_ACTION (parallel, isolated via supervisorScope, egress-gated)
 */
class PluginOrchestrator(
    private val enrichersProvider: () -> List<EnricherPlugin>,
    private val decisionPluginsProvider: () -> List<DecisionPlugin>,
    private val sinkPluginsProvider: () -> List<ActionSinkPlugin>,
    private val runtimeConfigProvider: () -> PluginRuntimeConfig = { PluginRuntimeConfig() },
    private val egressPolicyProvider: () -> DataEgressPolicy = { DataEgressPolicy() },
    private val conflictResolver: PluginConflictResolver = PluginConflictResolver(),
    private val clockNanos: () -> Long = System::nanoTime
) {
    suspend fun runDecisionPipeline(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): PluginPipelineResult {
        val config = runtimeConfigProvider()
        val egressPolicy = egressPolicyProvider()
        val traces = mutableListOf<PluginTraceEntry>()

        var currentNotification = notification
        val attributes = linkedMapOf<String, String>()

        // Stage 1: Serial Enrichers (ordered by effective priority, fail-open)
        val sortedEnrichers = enrichersProvider().sortedWith(
            compareBy({ config.effectivePriority(it.metadata) }, { it.metadata.id })
        )
        for (plugin in sortedEnrichers) {
            val meta = plugin.metadata
            if (!config.isEnabled(meta)) {
                traces += trace(meta, PluginTraceStatus.SKIPPED_DISABLED, 0L)
                continue
            }
            if (!isEgressPermitted(meta, egressPolicy)) {
                traces += trace(meta, PluginTraceStatus.SKIPPED_EGRESS_DENIED, 0L)
                continue
            }
            val started = clockNanos()
            val outcome = runPluginSafely(meta.timeoutMillis) {
                plugin.enrich(
                    EnrichContext(
                        notification = currentNotification,
                        rules = rules,
                        attributes = attributes.toMap()
                    )
                )
            }
            val elapsedMs = elapsedMillis(started)
            when (outcome) {
                is SafeCallResult.Success -> {
                    currentNotification = outcome.value.notification
                    attributes.putAll(outcome.value.attributes)
                    traces += trace(
                        meta = meta,
                        status = PluginTraceStatus.APPLIED,
                        durationMillis = elapsedMs,
                        detail = outcome.value.detail
                    )
                }
                is SafeCallResult.TimedOut -> {
                    traces += trace(
                        meta = meta,
                        status = PluginTraceStatus.TIMED_OUT,
                        durationMillis = elapsedMs,
                        detail = "Timed out after ${meta.timeoutMillis}ms"
                    )
                }
                is SafeCallResult.Failed -> {
                    traces += trace(
                        meta = meta,
                        status = PluginTraceStatus.FAILED,
                        durationMillis = elapsedMs,
                        detail = outcome.error.message ?: outcome.error.javaClass.simpleName
                    )
                }
            }
        }

        // Stage 2: Serial Decision Plugins (ordered, optional short-circuit, fail-open)
        val sortedDecisionPlugins = decisionPluginsProvider().sortedWith(
            compareBy({ config.effectivePriority(it.metadata) }, { it.metadata.id })
        )
        val proposals = mutableListOf<DecisionProposal>()
        var lastFailureNote: String? = null

        for (plugin in sortedDecisionPlugins) {
            val meta = plugin.metadata
            val effectivePriority = config.effectivePriority(meta)
            if (!config.isEnabled(meta)) {
                traces += trace(meta, PluginTraceStatus.SKIPPED_DISABLED, 0L)
                continue
            }
            if (!isEgressPermitted(meta, egressPolicy)) {
                traces += trace(meta, PluginTraceStatus.SKIPPED_EGRESS_DENIED, 0L)
                continue
            }
            val started = clockNanos()
            val outcome = runPluginSafely(meta.timeoutMillis) {
                plugin.decide(
                    DecisionContext(
                        notification = currentNotification,
                        rules = rules,
                        attributes = attributes.toMap()
                    )
                )
            }
            val elapsedMs = elapsedMillis(started)
            when (outcome) {
                is SafeCallResult.Success -> {
                    when (val decisionOutcome = outcome.value) {
                        is DecisionPluginOutcome.Decided -> {
                            proposals += DecisionProposal(
                                pluginId = meta.id,
                                priorityOrder = effectivePriority,
                                decision = decisionOutcome.decision
                            )
                            val status = if (decisionOutcome.shortCircuit) {
                                PluginTraceStatus.SHORT_CIRCUITED
                            } else {
                                PluginTraceStatus.APPLIED
                            }
                            traces += trace(
                                meta = meta,
                                status = status,
                                durationMillis = elapsedMs,
                                detail = decisionOutcome.detail
                            )
                            if (decisionOutcome.shortCircuit) {
                                break
                            }
                        }
                        is DecisionPluginOutcome.Pass -> {
                            traces += trace(
                                meta = meta,
                                status = PluginTraceStatus.PASSED,
                                durationMillis = elapsedMs,
                                detail = decisionOutcome.reason
                            )
                        }
                    }
                }
                is SafeCallResult.TimedOut -> {
                    lastFailureNote = "Plugin '${meta.id}' timed out after ${meta.timeoutMillis}ms."
                    traces += trace(
                        meta = meta,
                        status = PluginTraceStatus.TIMED_OUT,
                        durationMillis = elapsedMs,
                        detail = lastFailureNote
                    )
                }
                is SafeCallResult.Failed -> {
                    val reason = outcome.error.message ?: outcome.error.javaClass.simpleName
                    lastFailureNote = "Plugin '${meta.id}' failed: $reason"
                    traces += trace(
                        meta = meta,
                        status = PluginTraceStatus.FAILED,
                        durationMillis = elapsedMs,
                        detail = reason
                    )
                }
            }
        }

        val resolved = conflictResolver.resolve(
            notification = currentNotification,
            proposals = proposals,
            fallbackReason = lastFailureNote
                ?: "No decision plugin matched; kept by fail-open policy."
        )

        return PluginPipelineResult(
            enrichedNotification = currentNotification,
            attributes = attributes.toMap(),
            decision = resolved.decision,
            winningPluginId = resolved.winningPluginId,
            traces = traces
        )
    }

    /**
     * Stage 3: Runs all post-action sink plugins in parallel with independent timeouts,
     * failure isolation, and DataEgressPolicy gating.
     */
    suspend fun runPostActionSinks(context: PostActionContext): List<PluginTraceEntry> {
        val config = runtimeConfigProvider()
        val egressPolicy = egressPolicyProvider()
        val sortedSinks = sinkPluginsProvider().sortedWith(
            compareBy({ config.effectivePriority(it.metadata) }, { it.metadata.id })
        )
        if (sortedSinks.isEmpty()) return emptyList()

        return supervisorScope {
            sortedSinks.map { plugin ->
                async {
                    val meta = plugin.metadata
                    if (!config.isEnabled(meta)) {
                        return@async trace(meta, PluginTraceStatus.SKIPPED_DISABLED, 0L)
                    }
                    if (!isEgressPermitted(meta, egressPolicy)) {
                        return@async trace(meta, PluginTraceStatus.SKIPPED_EGRESS_DENIED, 0L)
                    }
                    val started = clockNanos()
                    val outcome = runPluginSafely(meta.timeoutMillis) {
                        plugin.execute(context)
                    }
                    val elapsedMs = elapsedMillis(started)
                    when (outcome) {
                        is SafeCallResult.Success -> {
                            val status = if (outcome.value.applied) {
                                PluginTraceStatus.APPLIED
                            } else {
                                PluginTraceStatus.PASSED
                            }
                            trace(
                                meta = meta,
                                status = status,
                                durationMillis = elapsedMs,
                                detail = outcome.value.detail
                            )
                        }
                        is SafeCallResult.TimedOut -> {
                            trace(
                                meta = meta,
                                status = PluginTraceStatus.TIMED_OUT,
                                durationMillis = elapsedMs,
                                detail = "Timed out after ${meta.timeoutMillis}ms"
                            )
                        }
                        is SafeCallResult.Failed -> {
                            trace(
                                meta = meta,
                                status = PluginTraceStatus.FAILED,
                                durationMillis = elapsedMs,
                                detail = outcome.error.message ?: outcome.error.javaClass.simpleName
                            )
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private fun isEgressPermitted(
        meta: PluginMetadata,
        policy: DataEgressPolicy
    ): Boolean {
        val target = meta.egressTarget ?: return true
        return policy.isAllowed(
            DataEgressRequest(
                target = target,
                containsNotificationContent = true,
                userInitiated = false
            )
        )
    }

    private suspend fun <T> runPluginSafely(
        timeoutMillis: Long,
        block: suspend () -> T
    ): SafeCallResult<T> {
        return try {
            val result = withTimeout(timeoutMillis) { block() }
            SafeCallResult.Success(result)
        } catch (timeout: TimeoutCancellationException) {
            SafeCallResult.TimedOut
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            SafeCallResult.Failed(error)
        }
    }

    private fun trace(
        meta: PluginMetadata,
        status: PluginTraceStatus,
        durationMillis: Long,
        detail: String? = null
    ): PluginTraceEntry = PluginTraceEntry(
        pluginId = meta.id,
        stage = meta.stage,
        executionMode = meta.executionMode,
        status = status,
        durationMillis = durationMillis,
        detail = detail
    )

    private fun elapsedMillis(startedNanos: Long): Long =
        ((clockNanos() - startedNanos) / 1_000_000L).coerceAtLeast(0L)

    private sealed interface SafeCallResult<out T> {
        data class Success<T>(val value: T) : SafeCallResult<T>
        data object TimedOut : SafeCallResult<Nothing>
        data class Failed(val error: Throwable) : SafeCallResult<Nothing>
    }
}
