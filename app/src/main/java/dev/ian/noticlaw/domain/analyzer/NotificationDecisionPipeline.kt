package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleDecision
import kotlinx.coroutines.TimeoutCancellationException
import timber.log.Timber

class NotificationDecisionPipeline(
    private val ruleEngine: FastRuleEngine,
    private val analyzer: NotificationAnalyzer,
    private val scheduler: InferenceScheduler,
    private val merger: DecisionMerger,
    private val onInferenceTimeout: () -> Unit = {}
) {
    suspend fun decide(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): NotificationDecision {
        val ruleDecision = ruleEngine.evaluate(notification, rules)
        if (ruleDecision is RuleDecision.Matched) {
            return merger.merge(notification, ruleDecision, null)
        }
        if (!rules.analysisEnabled) {
            return merger.analysisDisabled()
        }
        if (!notification.eligibility.mayClassify) {
            return merger.merge(notification, ruleDecision, null)
        }
        if (rules.semanticRules.isEmpty()) {
            return merger.noSemanticRuleConfigured()
        }

        var modelDurationMillis: Long? = null
        val modelResult = scheduler.run {
            val startedAt = System.nanoTime()
            try {
                analyzer.analyze(notification, rules)
            } finally {
                modelDurationMillis = (System.nanoTime() - startedAt) / 1_000_000
            }
        }
        modelResult.exceptionOrNull()?.let { failure ->
            if (failure is TimeoutCancellationException) {
                onInferenceTimeout()
            }
            Timber.w(
                failure,
                "event=model_analysis_failed package=%s key=%s",
                notification.packageName,
                notification.key
            )
        }
        return merger
            .merge(notification, ruleDecision, modelResult)
            .copy(modelDurationMillis = modelDurationMillis)
    }
}
