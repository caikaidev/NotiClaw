package dev.ian.noticlaw.domain.rules

import dev.ian.noticlaw.domain.analyzer.Priority

data class AnalysisRules(
    val analysisEnabled: Boolean = true,
    val deterministicRules: List<DeterministicRule> = emptyList(),
    val semanticRules: List<String> = emptyList()
)

data class DeterministicRule(
    val id: String,
    val packageName: String? = null,
    val senderContains: String? = null,
    val titleContains: String? = null,
    val bodyContains: String? = null,
    val priority: Priority
)
