package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.plugin.PluginRegistry
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginConflictResolverAndBuiltInTest {

    @Test
    fun resolverBlocksDismissWhenObservationIsPartial() {
        val resolver = PluginConflictResolver()
        val resolved = resolver.resolve(
            notification = testNotification(status = ObservationStatus.PARTIAL),
            proposals = listOf(
                DecisionProposal(
                    pluginId = "aggressive_filter",
                    priorityOrder = 10,
                    decision = NotificationDecision(
                        priority = Priority.LOW,
                        summary = null,
                        confidence = 0.95f,
                        reason = "Spam",
                        source = DecisionSource.HARD_RULE,
                        action = ActionDirective.DISMISS
                    )
                )
            )
        )

        assertEquals(ActionDirective.KEEP, resolved.decision.action)
        assertNotNull(resolved.decision.fallbackReason)
    }

    @Test
    fun textNormalizerPreservesRedactedNotificationsAndCleansEligibleText() = runTest {
        val plugin = TextNormalizerEnricherPlugin()

        val redacted = testNotification(
            status = ObservationStatus.REDACTED,
            title = "  Hidden\u200B  ",
            body = "  Content\uFEFF  "
        )
        val redactedOutcome = plugin.enrich(EnrichContext(redacted, AnalysisRules()))
        assertEquals(redacted, redactedOutcome.notification)

        val normal = testNotification(
            status = ObservationStatus.COMPLETE,
            title = "  Bank\u200B   Alert  ",
            body = "Code:\u00A0\u00A0123456\uFEFF"
        )
        val normalOutcome = plugin.enrich(EnrichContext(normal, AnalysisRules()))
        assertEquals("Bank Alert", normalOutcome.notification.title)
        assertEquals("Code: 123456", normalOutcome.notification.body)
        assertEquals("true", normalOutcome.attributes[TextNormalizerEnricherPlugin.ATTR_TEXT_NORMALIZED])
    }

    @Test
    fun registryReordersSiblingsWithinSameStageOnly() {
        val firstDecision = FastRuleDecisionPlugin()
        val secondDecision = object : DecisionPlugin {
            override val metadata = PluginMetadata(
                id = "secondary_decision",
                displayName = "Secondary",
                description = "Runs after fast rules",
                stage = PluginStage.DECISION,
                priority = 20
            )

            override suspend fun decide(context: DecisionContext): DecisionPluginOutcome =
                DecisionPluginOutcome.Pass()
        }
        val enricher = TextNormalizerEnricherPlugin()

        val registry = PluginRegistry(listOf(enricher, firstDecision, secondDecision))
        val initialConfig = PluginRuntimeConfig()

        assertNull(registry.computeStageReorder(firstDecision.metadata.id, moveUp = true, config = initialConfig))

        val swapped = registry.computeStageReorder(
            pluginId = secondDecision.metadata.id,
            moveUp = true,
            config = initialConfig
        )
        assertNotNull(swapped)
        val updatedConfig = PluginRuntimeConfig(priorityOverrides = swapped!!)
        val decisionIdsInOrder = registry.descriptors(updatedConfig)
            .filter { it.stage == PluginStage.DECISION }
            .map { it.id }
        assertEquals(listOf("secondary_decision", FastRuleDecisionPlugin.PLUGIN_ID), decisionIdsInOrder)
    }

    @Test
    fun auditFormatGroupsSerialAndParallelStagesClearly() {
        val formatted = PluginAuditFormat.format(
            listOf(
                PluginTraceEntry(
                    pluginId = TextNormalizerEnricherPlugin.PLUGIN_ID,
                    stage = PluginStage.ENRICH,
                    executionMode = PluginExecutionMode.SERIAL,
                    status = PluginTraceStatus.APPLIED,
                    durationMillis = 1L
                ),
                PluginTraceEntry(
                    pluginId = FastRuleDecisionPlugin.PLUGIN_ID,
                    stage = PluginStage.DECISION,
                    executionMode = PluginExecutionMode.SERIAL,
                    status = PluginTraceStatus.SHORT_CIRCUITED,
                    durationMillis = 2L
                ),
                PluginTraceEntry(
                    pluginId = "forward_sink",
                    stage = PluginStage.POST_ACTION,
                    executionMode = PluginExecutionMode.PARALLEL,
                    status = PluginTraceStatus.APPLIED,
                    durationMillis = 4L
                ),
                PluginTraceEntry(
                    pluginId = "corpus_sink",
                    stage = PluginStage.POST_ACTION,
                    executionMode = PluginExecutionMode.PARALLEL,
                    status = PluginTraceStatus.APPLIED,
                    durationMillis = 3L
                )
            )
        )

        assertNotNull(formatted)
        assertTrue(formatted!!.contains("ENRICH[SERIAL]: text_normalizer_enricher=APPLIED(1ms)"))
        assertTrue(formatted.contains("DECISION[SERIAL]: fast_rule_decision=SHORT_CIRCUITED(2ms)"))
        assertTrue(formatted.contains("POST_ACTION[PARALLEL]: forward_sink=APPLIED(4ms), corpus_sink=APPLIED(3ms)"))
    }
}
