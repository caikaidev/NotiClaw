package dev.ian.noticlaw.domain.rules

import dev.ian.noticlaw.domain.analyzer.Priority

sealed interface RuleDecision {
    data object NoMatch : RuleDecision

    data class Matched(
        val ruleId: String,
        val priority: Priority,
        val reason: String
    ) : RuleDecision
}
