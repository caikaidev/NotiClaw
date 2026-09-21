package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.DeterministicRule
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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

    @Test
    fun unmonitoredAppSkipsAnalyzerWithoutThrowing() = runTest {
        var analyzerCalls = 0
        val pipeline = pipeline(
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    analyzerCalls++
                    error("Analyzer should not be called")
                }
            }
        )

        val decision = pipeline.decide(
            notification = testNotification(),
            rules = AnalysisRules(analysisEnabled = false)
        )

        assertEquals(0, analyzerCalls)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals(
            "The source app is not selected for monitoring.",
            decision.fallbackReason
        )
    }

    @Test
    fun monitoredAppWithoutSemanticRuleSkipsAnalyzer() = runTest {
        var analyzerCalls = 0
        val pipeline = pipeline(
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    analyzerCalls++
                    error("Analyzer should not be called")
                }
            }
        )

        val decision = pipeline.decide(
            notification = testNotification(),
            rules = AnalysisRules(analysisEnabled = true, semanticRules = emptyList())
        )

        assertEquals(0, analyzerCalls)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals(
            "No semantic rule is configured for the source app; model analysis was skipped.",
            decision.fallbackReason
        )
    }

    @Test
    fun modelDecisionCarriesInferenceDuration() = runTest {
        val pipeline = pipeline(
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    delay(10)
                    return AnalysisResult(
                        priority = Priority.HIGH,
                        summary = "summary",
                        confidence = 0.9f,
                        reason = "reason",
                        source = DecisionSource.LOCAL_MODEL
                    )
                }
            }
        )

        val decision = pipeline.decide(
            notification = testNotification(),
            rules = AnalysisRules(analysisEnabled = true, semanticRules = listOf("bills"))
        )

        assertEquals(DecisionSource.LOCAL_MODEL, decision.source)
        assertNotNull(decision.modelDurationMillis)
    }

    @Test
    fun inferenceTimeoutFailsOpenAndNotifiesResetCallback() = runTest {
        var timeoutCallbacks = 0
        val pipeline = NotificationDecisionPipeline(
            ruleEngine = FastRuleEngine(),
            analyzer = object : NotificationAnalyzer {
                override suspend fun analyze(
                    notification: NormalizedNotification,
                    rules: AnalysisRules
                ): AnalysisResult {
                    delay(10_000)
                    error("Analyzer should have timed out")
                }
            },
            scheduler = InferenceScheduler(
                queueTimeoutMillis = 1_000,
                inferenceTimeoutMillis = 1_000
            ),
            merger = DecisionMerger(),
            onInferenceTimeout = { timeoutCallbacks++ }
        )

        val decision = pipeline.decide(
            notification = testNotification(),
            rules = AnalysisRules(analysisEnabled = true, semanticRules = listOf("bills"))
        )

        assertEquals(1, timeoutCallbacks)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertTrue(decision.fallbackReason.orEmpty().contains("Timed out"))
    }

    private fun pipeline(analyzer: NotificationAnalyzer): NotificationDecisionPipeline =
        NotificationDecisionPipeline(
            ruleEngine = FastRuleEngine(),
            analyzer = analyzer,
            scheduler = InferenceScheduler(),
            merger = DecisionMerger()
        )
}
