package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.DeterministicRule
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationDecisionPipelineTest {
    @Test
    fun hardRuleSkipsAnalyzerAndReachesActionDecision() = runTest {
        var analyzerCalls = 0
        val pipeline = NotificationDecisionPipeline(
            ruleEngine = FastRuleEngine(),
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: dev.ian.noticlaw.domain.notification.NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    analyzerCalls++
                    error("Analyzer should not be called")
                }
            },
            scheduler = InferenceScheduler(),
            merger = DecisionMerger()
        )

        val decision = pipeline.decide(
            notification = testNotification(),
            rules = AnalysisRules(
                deterministicRules = listOf(
                    DeterministicRule(
                        id = "urgent",
                        titleContains = "family",
                        priority = Priority.HIGH
                    )
                )
            )
        )

        assertEquals(0, analyzerCalls)
        assertEquals(DecisionSource.HARD_RULE, decision.source)
        assertEquals(ActionDirective.RE_NOTIFY, decision.action)
    }
}
