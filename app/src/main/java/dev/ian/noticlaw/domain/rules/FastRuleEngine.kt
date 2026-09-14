package dev.ian.noticlaw.domain.rules

import dev.ian.noticlaw.domain.notification.NormalizedNotification

class FastRuleEngine {
    fun evaluate(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): RuleDecision {
        val rule = rules.deterministicRules.firstOrNull { it.matches(notification) }
            ?: return RuleDecision.NoMatch
        return RuleDecision.Matched(
            ruleId = rule.id,
            priority = rule.priority,
            reason = "Matched explicit user rule '${rule.id}'."
        )
    }

    private fun DeterministicRule.matches(notification: NormalizedNotification): Boolean {
        if (packageName != null && packageName != notification.packageName) {
            return false
        }
        if (
            senderContains != null &&
            notification.messages.none { it.sender.containsIgnoreCase(senderContains) }
        ) {
            return false
        }
        if (
            titleContains != null &&
            !notification.displayTitle().containsIgnoreCase(titleContains)
        ) {
            return false
        }
        if (
            bodyContains != null &&
            !notification.displayContent().contains(bodyContains, ignoreCase = true)
        ) {
            return false
        }
        return true
    }

    private fun String?.containsIgnoreCase(value: String): Boolean =
        this?.contains(value, ignoreCase = true) == true
}
