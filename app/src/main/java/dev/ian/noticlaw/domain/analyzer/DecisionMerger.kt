package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.RuleDecision

class DecisionMerger(
    private val minimumModelConfidence: Float = 0.55f,
    private val allowModelAutoDismiss: Boolean = false
) {
    fun merge(
        notification: NormalizedNotification,
        ruleDecision: RuleDecision,
        modelResult: Result<AnalysisResult>?
    ): NotificationDecision {
        if (ruleDecision is RuleDecision.Matched) {
            return buildDecision(
                notification = notification,
                result = AnalysisResult(
                    priority = ruleDecision.priority,
                    summary = null,
                    confidence = 1f,
                    reason = ruleDecision.reason,
                    source = DecisionSource.HARD_RULE
                ),
                allowDismiss = true
            )
        }

        if (!notification.eligibility.mayClassify) {
            return defaultKeep(
                notification.eligibility.reason ?: "Notification context is insufficient."
            )
        }

        val result = modelResult?.getOrNull()
        if (result == null) {
            val failure = modelResult?.exceptionOrNull()?.message
            return defaultKeep(failure ?: "Model is unavailable.")
        }
        if (result.source != DecisionSource.LOCAL_MODEL &&
            result.source != DecisionSource.REMOTE_MODEL
        ) {
            return defaultKeep("Analyzer returned an invalid decision source.")
        }
        if (!result.confidence.isFinite() || result.confidence !in 0f..1f) {
            return defaultKeep("Model returned invalid confidence.")
        }
        if (result.confidence < minimumModelConfidence) {
            return defaultKeep(
                "Model confidence is below the safety threshold.",
                modelConfidence = result.confidence
            )
        }

        return buildDecision(
            notification = notification,
            result = result,
            allowDismiss = allowModelAutoDismiss
        )
    }

    private fun buildDecision(
        notification: NormalizedNotification,
        result: AnalysisResult,
        allowDismiss: Boolean
    ): NotificationDecision {
        val action = when (result.priority) {
            Priority.HIGH -> ActionDirective.RE_NOTIFY
            Priority.NORMAL -> ActionDirective.KEEP
            Priority.LOW -> if (allowDismiss && notification.eligibility.mayAutoDismiss) {
                ActionDirective.DISMISS
            } else {
                ActionDirective.KEEP
            }
        }
        return NotificationDecision(
            priority = result.priority,
            summary = result.summary,
            confidence = result.confidence,
            reason = result.reason ?: "No explanation was provided.",
            source = result.source,
            action = action
        )
    }

    fun analysisDisabled(): NotificationDecision =
        defaultKeep("The source app is not selected for monitoring.")

    companion object {
        fun modelTimeoutReason(timeoutMillis: Long): String =
            "Model timed out after $timeoutMillis ms; kept the rule result."
    }

    /** Rule-only result used while the model verdict is computed in the background. */
    fun modelDeferred(reason: String): NotificationDecision =
        defaultKeep(reason).copy(modelDeferred = true)

    fun noSemanticRuleConfigured(): NotificationDecision = defaultKeep(
        "No semantic rule is configured for the source app; model analysis was skipped."
    )

    private fun defaultKeep(
        reason: String,
        modelConfidence: Float? = null
    ): NotificationDecision = NotificationDecision(
        priority = Priority.NORMAL,
        summary = null,
        confidence = modelConfidence ?: 1f,
        reason = "Kept by fail-open policy.",
        source = DecisionSource.DEFAULT,
        action = ActionDirective.KEEP,
        fallbackReason = reason
    )
}
