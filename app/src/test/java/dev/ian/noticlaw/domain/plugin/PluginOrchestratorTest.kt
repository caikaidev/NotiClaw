package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.DeterministicRule
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressTarget
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginOrchestratorTest {

    @Test
    fun enrichersRunSeriallyByPriorityAndFailOpenOnErrors() = runTest {
        val executionOrder = mutableListOf<String>()
        val second = object : EnricherPlugin {
            override val metadata = PluginMetadata(
                id = "enrich_second",
                displayName = "Second",
                description = "Appends tag after first",
                stage = PluginStage.ENRICH,
                priority = 20
            )

            override suspend fun enrich(context: EnrichContext): EnrichOutcome {
                executionOrder += metadata.id
                val prev = context.attributes["step1"]
                return EnrichOutcome(
                    notification = context.notification.copy(
                        body = "${context.notification.body} [after:$prev]"
                    ),
                    attributes = mapOf("step2" to "done")
                )
            }
        }
        val failing = object : EnricherPlugin {
            override val metadata = PluginMetadata(
                id = "enrich_failing",
                displayName = "Failing",
                description = "Throws between first and second",
                stage = PluginStage.ENRICH,
                priority = 15
            )

            override suspend fun enrich(context: EnrichContext): EnrichOutcome {
                executionOrder += metadata.id
                error("boom")
            }
        }
        val first = object : EnricherPlugin {
            override val metadata = PluginMetadata(
                id = "enrich_first",
                displayName = "First",
                description = "Runs first",
                stage = PluginStage.ENRICH,
                priority = 10
            )

            override suspend fun enrich(context: EnrichContext): EnrichOutcome {
                executionOrder += metadata.id
                return EnrichOutcome(
                    notification = context.notification.copy(body = "cleaned"),
                    attributes = mapOf("step1" to "ok")
                )
            }
        }

        val orchestrator = PluginOrchestrator(
            enrichersProvider = { listOf(second, failing, first) },
            decisionPluginsProvider = { emptyList() },
            sinkPluginsProvider = { emptyList() }
        )

        val result = orchestrator.runDecisionPipeline(
            notification = testNotification(body = "raw"),
            rules = AnalysisRules()
        )

        assertEquals(listOf("enrich_first", "enrich_failing", "enrich_second"), executionOrder)
        assertEquals("cleaned [after:ok]", result.enrichedNotification.body)
        assertEquals("ok", result.attributes["step1"])
        assertEquals("done", result.attributes["step2"])
        assertEquals(
            listOf(
                PluginTraceStatus.APPLIED,
                PluginTraceStatus.FAILED,
                PluginTraceStatus.APPLIED
            ),
            result.traces.map { it.status }
        )
        assertEquals(ActionDirective.KEEP, result.decision.action)
    }

    @Test
    fun shortCircuitDecisionPluginSkipsDownstreamAiPlugin() = runTest {
        var analyzerCalls = 0
        val aiPlugin = AiModelDecisionPlugin(
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    analyzerCalls++
                    error("AI should be skipped when FastRule matches")
                }
            },
            scheduler = InferenceScheduler()
        )
        val orchestrator = PluginOrchestrator(
            enrichersProvider = { listOf(TextNormalizerEnricherPlugin()) },
            decisionPluginsProvider = { listOf(aiPlugin, FastRuleDecisionPlugin()) },
            sinkPluginsProvider = { emptyList() }
        )

        val result = orchestrator.runDecisionPipeline(
            notification = testNotification(title = "Fam\u200Bily   Alert"),
            rules = AnalysisRules(
                deterministicRules = listOf(
                    DeterministicRule(
                        id = "family_rule",
                        titleContains = "Family Alert",
                        priority = Priority.HIGH
                    )
                )
            )
        )

        assertEquals(0, analyzerCalls)
        assertEquals(FastRuleDecisionPlugin.PLUGIN_ID, result.winningPluginId)
        assertEquals(Priority.HIGH, result.decision.priority)
        assertEquals(ActionDirective.RE_NOTIFY, result.decision.action)
        assertTrue(result.traces.any {
            it.pluginId == FastRuleDecisionPlugin.PLUGIN_ID &&
                it.status == PluginTraceStatus.SHORT_CIRCUITED
        })
        assertFalse(result.traces.any { it.pluginId == AiModelDecisionPlugin.PLUGIN_ID })
    }

    @Test
    fun nonShortCircuitingDecisionPluginsResolveConflictsWithSafetyFirst() = runTest {
        val dismissPlugin = object : DecisionPlugin {
            override val metadata = PluginMetadata(
                id = "dismiss_plugin",
                displayName = "Dismiss",
                description = "Suggests LOW/DISMISS",
                stage = PluginStage.DECISION,
                priority = 10
            )

            override suspend fun decide(context: DecisionContext): DecisionPluginOutcome =
                DecisionPluginOutcome.Decided(
                    decision = NotificationDecision(
                        priority = Priority.LOW,
                        summary = null,
                        confidence = 0.99f,
                        reason = "Looks like noise",
                        source = DecisionSource.HARD_RULE,
                        action = ActionDirective.DISMISS
                    ),
                    shortCircuit = false
                )
        }
        val keepHighPlugin = object : DecisionPlugin {
            override val metadata = PluginMetadata(
                id = "urgent_plugin",
                displayName = "Urgent",
                description = "Suggests HIGH/RE_NOTIFY",
                stage = PluginStage.DECISION,
                priority = 20
            )

            override suspend fun decide(context: DecisionContext): DecisionPluginOutcome =
                DecisionPluginOutcome.Decided(
                    decision = NotificationDecision(
                        priority = Priority.HIGH,
                        summary = "Urgent summary",
                        confidence = 0.85f,
                        reason = "Contains urgent signal",
                        source = DecisionSource.LOCAL_MODEL,
                        action = ActionDirective.RE_NOTIFY
                    ),
                    shortCircuit = false
                )
        }

        val orchestrator = PluginOrchestrator(
            enrichersProvider = { emptyList() },
            decisionPluginsProvider = { listOf(dismissPlugin, keepHighPlugin) },
            sinkPluginsProvider = { emptyList() }
        )

        val result = orchestrator.runDecisionPipeline(
            notification = testNotification(status = ObservationStatus.COMPLETE),
            rules = AnalysisRules()
        )

        assertEquals("urgent_plugin", result.winningPluginId)
        assertEquals(ActionDirective.RE_NOTIFY, result.decision.action)
        assertEquals(Priority.HIGH, result.decision.priority)
        assertEquals("Urgent summary", result.decision.summary)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun postActionSinksRunInParallelAndIsolateFailuresAndTimeouts() = runTest {
        val completed = mutableListOf<String>()
        val sinkA = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "sink_a",
                displayName = "Sink A",
                description = "Takes 200ms",
                stage = PluginStage.POST_ACTION,
                priority = 10,
                timeoutMillis = 1_000L
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                delay(200)
                completed += metadata.id
                return SinkOutcome(detail = "ok")
            }
        }
        val sinkB = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "sink_b_fail",
                displayName = "Sink B",
                description = "Fails after 50ms",
                stage = PluginStage.POST_ACTION,
                priority = 20,
                timeoutMillis = 1_000L
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                delay(50)
                error("network down")
            }
        }
        val sinkC = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "sink_c_timeout",
                displayName = "Sink C",
                description = "Exceeds 150ms timeout",
                stage = PluginStage.POST_ACTION,
                priority = 30,
                timeoutMillis = 150L
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                delay(5_000)
                return SinkOutcome(detail = "never")
            }
        }
        val sinkD = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "sink_d",
                displayName = "Sink D",
                description = "Takes 200ms in parallel with A",
                stage = PluginStage.POST_ACTION,
                priority = 40,
                timeoutMillis = 1_000L
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                delay(200)
                completed += metadata.id
                return SinkOutcome(detail = "ok")
            }
        }

        val orchestrator = PluginOrchestrator(
            enrichersProvider = { emptyList() },
            decisionPluginsProvider = { emptyList() },
            sinkPluginsProvider = { listOf(sinkA, sinkB, sinkC, sinkD) }
        )

        val startTime = currentTime
        val decision = NotificationDecision(
            priority = Priority.NORMAL,
            summary = null,
            confidence = 1f,
            reason = "test",
            source = DecisionSource.DEFAULT,
            action = ActionDirective.KEEP
        )
        val traces = orchestrator.runPostActionSinks(
            PostActionContext(
                notification = testNotification(),
                decision = decision,
                effectiveDecision = decision,
                auditId = 1L
            )
        )
        val totalVirtualTime = currentTime - startTime

        // Parallel execution finishes in ~200ms (max of siblings) instead of 200+50+150+200=600ms.
        assertTrue("Expected parallel execution under 350ms, was ${totalVirtualTime}ms", totalVirtualTime < 350L)
        assertEquals(setOf("sink_a", "sink_d"), completed.toSet())
        val statusById = traces.associate { it.pluginId to it.status }
        assertEquals(PluginTraceStatus.APPLIED, statusById["sink_a"])
        assertEquals(PluginTraceStatus.FAILED, statusById["sink_b_fail"])
        assertEquals(PluginTraceStatus.TIMED_OUT, statusById["sink_c_timeout"])
        assertEquals(PluginTraceStatus.APPLIED, statusById["sink_d"])
    }

    @Test
    fun egressPolicyAndDisabledFlagsGatePluginsCleanly() = runTest {
        var executedCount = 0
        val gatedSink = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "forward_sink_test",
                displayName = "Forward",
                description = "Requires forward egress",
                stage = PluginStage.POST_ACTION,
                egressTarget = DataEgressTarget.FORWARD
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                executedCount++
                return SinkOutcome()
            }
        }
        val disabledSink = object : ActionSinkPlugin {
            override val metadata = PluginMetadata(
                id = "disabled_sink_test",
                displayName = "Disabled",
                description = "Disabled by config",
                stage = PluginStage.POST_ACTION
            )

            override suspend fun execute(context: PostActionContext): SinkOutcome {
                executedCount++
                return SinkOutcome()
            }
        }

        val decision = NotificationDecision(
            priority = Priority.NORMAL,
            summary = null,
            confidence = 1f,
            reason = "test",
            source = DecisionSource.DEFAULT,
            action = ActionDirective.KEEP
        )
        val context = PostActionContext(
            notification = testNotification(),
            decision = decision,
            effectiveDecision = decision,
            auditId = 2L
        )

        val blockedOrchestrator = PluginOrchestrator(
            enrichersProvider = { emptyList() },
            decisionPluginsProvider = { emptyList() },
            sinkPluginsProvider = { listOf(gatedSink, disabledSink) },
            runtimeConfigProvider = {
                PluginRuntimeConfig(enabledOverrides = mapOf("disabled_sink_test" to false))
            },
            egressPolicyProvider = { DataEgressPolicy(forwardAllowed = false) }
        )

        val blockedTraces = blockedOrchestrator.runPostActionSinks(context)
        assertEquals(0, executedCount)
        assertEquals(
            PluginTraceStatus.SKIPPED_EGRESS_DENIED,
            blockedTraces.first { it.pluginId == "forward_sink_test" }.status
        )
        assertEquals(
            PluginTraceStatus.SKIPPED_DISABLED,
            blockedTraces.first { it.pluginId == "disabled_sink_test" }.status
        )

        val allowedOrchestrator = PluginOrchestrator(
            enrichersProvider = { emptyList() },
            decisionPluginsProvider = { emptyList() },
            sinkPluginsProvider = { listOf(gatedSink) },
            egressPolicyProvider = { DataEgressPolicy(forwardAllowed = true) }
        )
        val allowedTraces = allowedOrchestrator.runPostActionSinks(context)
        assertEquals(1, executedCount)
        assertEquals(PluginTraceStatus.APPLIED, allowedTraces.single().status)
    }
}
