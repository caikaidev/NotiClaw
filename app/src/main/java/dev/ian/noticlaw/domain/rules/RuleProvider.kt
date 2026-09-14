package dev.ian.noticlaw.domain.rules

import dev.ian.noticlaw.domain.notification.NormalizedNotification

fun interface RuleProvider {
    suspend fun rulesFor(notification: NormalizedNotification): AnalysisRules
}

class EmptyRuleProvider : RuleProvider {
    override suspend fun rulesFor(notification: NormalizedNotification): AnalysisRules =
        AnalysisRules()
}
