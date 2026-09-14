package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleDecision

class NotificationDecisionPipeline(
    private val ruleEngine: FastRuleEngine,
    private val analyzer: NotificationAnalyzer,
    private val scheduler: InferenceScheduler,
    private val merger: DecisionMerger
) {
    suspend fun decide(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): NotificationDecision {
        val ruleDecision = ruleEngine.evaluate(notification, rules)
        val modelResult = when {
            ruleDecision is RuleDecision.Matched -> null
            !rules.analysisEnabled -> Result.failure(
                IllegalStateException("The source app is not selected for monitoring.")
            )
            !notification.eligibility.mayClassify -> null
            else -> scheduler.run {
                analyzer.analyze(notification, rules)
            }
        }
        return merger.merge(notification, ruleDecision, modelResult)
    }
}
