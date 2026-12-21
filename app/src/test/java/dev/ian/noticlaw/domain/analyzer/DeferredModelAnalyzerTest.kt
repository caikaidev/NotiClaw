package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.domain.plugin.AiModelDecisionPlugin
import dev.ian.noticlaw.domain.plugin.DecisionContext
import dev.ian.noticlaw.domain.plugin.DecisionPluginOutcome
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredModelAnalyzerTest {
    private val rules = AnalysisRules(semanticRules = listOf("Family messages are urgent"))
    private val notification = testNotification(status = ObservationStatus.COMPLETE)

    private class CountingAnalyzer(
        private val delayMillis: Long = 0L,
        private val priority: Priority = Priority.HIGH
    ) : NotificationAnalyzer {
        var calls = 0
        override suspend fun analyze(notification: NormalizedNotification, rules: AnalysisRules): AnalysisResult {
            calls++
            delay(delayMillis)
            return AnalysisResult(priority, "Call back", 1f, "Family", DecisionSource.LOCAL_MODEL)
        }
    }

    @Test
    fun coldModelReturnsRuleResultAtOnceAndStartsWarmUp() = runTest {
        val analyzer = CountingAnalyzer()
        var coldSignals = 0
        val plugin = AiModelDecisionPlugin(
            analyzer = analyzer,
            scheduler = InferenceScheduler(),
            isModelLoaded = { false },
            onModelCold = { coldSignals++ }
        )

        val decision = (plugin.decide(DecisionContext(notification, rules)) as DecisionPluginOutcome.Decided).decision

        assertEquals("the hot path must not touch a cold model", 0, analyzer.calls)
        assertEquals(1, coldSignals)
        assertTrue(decision.modelDeferred)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals(AiModelDecisionPlugin.DEFERRED_COLD_REASON, decision.fallbackReason)
    }

    @Test
    fun ruleHitSuchAsChargeNoticeDoesNotWaitForWarmModel() = runTest {
        val analyzer = CountingAnalyzer()
        val plugin = AiModelDecisionPlugin(
            analyzer = analyzer,
            scheduler = InferenceScheduler(),
            isModelLoaded = { true },
            modelWaitBypass = { "charge notice" }
        )

        val decision = (plugin.decide(DecisionContext(notification, rules)) as DecisionPluginOutcome.Decided).decision

        assertEquals(0, analyzer.calls)
        assertTrue(decision.modelDeferred)
        assertTrue(decision.fallbackReason!!.contains("charge notice"))
    }

    @Test
    fun warmModelIsStillAwaited() = runTest {
        val analyzer = CountingAnalyzer()
        val plugin = AiModelDecisionPlugin(
            analyzer = analyzer,
            scheduler = InferenceScheduler(),
            isModelLoaded = { true }
        )

        val decision = (plugin.decide(DecisionContext(notification, rules)) as DecisionPluginOutcome.Decided).decision

        assertEquals(1, analyzer.calls)
        assertFalse(decision.modelDeferred)
        assertEquals(DecisionSource.LOCAL_MODEL, decision.source)
        assertEquals(Priority.HIGH, decision.priority)
    }

    @Test
    fun inferenceTimeoutFallsBackToRuleResultAndRecordsWhy() = runTest {
        var timeouts = 0
        val plugin = AiModelDecisionPlugin(
            analyzer = CountingAnalyzer(delayMillis = 60_000L),
            scheduler = InferenceScheduler(inferenceTimeoutMillis = 30_000L),
            onInferenceTimeout = { timeouts++ },
            isModelLoaded = { true }
        )

        val decision = (plugin.decide(DecisionContext(notification, rules)) as DecisionPluginOutcome.Decided).decision

        assertEquals(1, timeouts)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals(DecisionMerger.modelTimeoutReason(30_000L), decision.fallbackReason)
    }

    @Test
    fun deferredAnalysisWaitsForColdLoadLongerThanInferenceBudget() = runTest {
        val analyzer = CountingAnalyzer(delayMillis = 13_500L)
        var warmUps = 0
        val deferred = DeferredModelAnalyzer(
            scope = backgroundScope,
            analyzer = analyzer,
            scheduler = InferenceScheduler(inferenceTimeoutMillis = 30_000L),
            warmUp = {
                warmUps++
                delay(41_600L)
                true
            }
        )
        val result = CompletableDeferred<NotificationDecision>()

        deferred.submit(DeferredModelRequest(7L, notification, rules)) { result.complete(it) }
        val decision = withTimeout(120_000L) { result.await() }

        assertEquals(1, warmUps)
        assertEquals(1, analyzer.calls)
        assertEquals(DecisionSource.LOCAL_MODEL, decision.source)
        assertEquals(Priority.HIGH, decision.priority)
        assertFalse(decision.modelDeferred)
        assertNull(decision.fallbackReason)
    }

    @Test
    fun deferredAnalysisKeepsRuleResultWhenModelCannotLoad() = runTest {
        val analyzer = CountingAnalyzer()
        val deferred = DeferredModelAnalyzer(
            scope = backgroundScope,
            analyzer = analyzer,
            scheduler = InferenceScheduler(),
            warmUp = { false }
        )

        val decision = deferred.analyze(DeferredModelRequest(1L, notification, rules))

        assertEquals(0, analyzer.calls)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(DeferredModelAnalyzer.MODEL_UNAVAILABLE_REASON, decision.fallbackReason)
    }

    @Test
    fun deferredInferenceTimeoutIsRecorded() = runTest {
        var timeouts = 0
        val deferred = DeferredModelAnalyzer(
            scope = backgroundScope,
            analyzer = CountingAnalyzer(delayMillis = 45_000L),
            scheduler = InferenceScheduler(inferenceTimeoutMillis = 30_000L),
            onInferenceTimeout = { timeouts++ }
        )

        val decision = deferred.analyze(DeferredModelRequest(1L, notification, rules))

        assertEquals(1, timeouts)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(DecisionMerger.modelTimeoutReason(30_000L), decision.fallbackReason)
    }

    @Test
    fun deferredRequestsRunOneAtATimeInOrder() = runTest {
        val analyzer = CountingAnalyzer(delayMillis = 1_000L)
        val deferred = DeferredModelAnalyzer(
            scope = backgroundScope,
            analyzer = analyzer,
            scheduler = InferenceScheduler()
        )
        val order = mutableListOf<Long>()
        val done = CompletableDeferred<Unit>()

        listOf(1L, 2L, 3L).forEach { id ->
            deferred.submit(DeferredModelRequest(id, notification, rules)) {
                order += id
                if (order.size == 3) done.complete(Unit)
            }
        }
        withTimeout(60_000L) { done.await() }

        assertEquals(listOf(1L, 2L, 3L), order)
        assertEquals(3, analyzer.calls)
    }
}
