package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.privacy.DataEgressTarget

enum class PluginStage {
    ENRICH,
    DECISION,
    POST_ACTION
}

enum class PluginExecutionMode {
    SERIAL,
    PARALLEL
}

data class PluginMetadata(
    val id: String,
    val displayName: String,
    val description: String,
    val stage: PluginStage,
    val executionMode: PluginExecutionMode = when (stage) {
        PluginStage.ENRICH, PluginStage.DECISION -> PluginExecutionMode.SERIAL
        PluginStage.POST_ACTION -> PluginExecutionMode.PARALLEL
    },
    val priority: Int = 100,
    val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    val egressTarget: DataEgressTarget? = null,
    val canDisable: Boolean = true,
    val defaultEnabled: Boolean = true
) {
    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 3_000L
        const val AI_DECISION_TIMEOUT_MILLIS = 38_000L
        const val SINK_TIMEOUT_MILLIS = 5_000L
    }
}

sealed interface NotificationPlugin {
    val metadata: PluginMetadata
}

data class EnrichContext(
    val notification: NormalizedNotification,
    val rules: AnalysisRules,
    val attributes: Map<String, String> = emptyMap()
)

data class EnrichOutcome(
    val notification: NormalizedNotification,
    val attributes: Map<String, String> = emptyMap(),
    val detail: String? = null
)

interface EnricherPlugin : NotificationPlugin {
    suspend fun enrich(context: EnrichContext): EnrichOutcome
}

data class DecisionContext(
    val notification: NormalizedNotification,
    val rules: AnalysisRules,
    val attributes: Map<String, String> = emptyMap()
)

sealed interface DecisionPluginOutcome {
    data class Decided(
        val decision: NotificationDecision,
        val shortCircuit: Boolean = true,
        val detail: String? = null
    ) : DecisionPluginOutcome

    data class Pass(
        val reason: String? = null
    ) : DecisionPluginOutcome
}

interface DecisionPlugin : NotificationPlugin {
    suspend fun decide(context: DecisionContext): DecisionPluginOutcome
}

data class PostActionContext(
    val notification: NormalizedNotification,
    val decision: NotificationDecision,
    val effectiveDecision: NotificationDecision,
    val auditId: Long,
    val attributes: Map<String, String> = emptyMap()
)

data class SinkOutcome(
    val detail: String? = null,
    val applied: Boolean = true
)

interface ActionSinkPlugin : NotificationPlugin {
    suspend fun execute(context: PostActionContext): SinkOutcome
}

enum class PluginTraceStatus {
    APPLIED,
    SHORT_CIRCUITED,
    PASSED,
    SKIPPED_DISABLED,
    SKIPPED_EGRESS_DENIED,
    TIMED_OUT,
    FAILED
}

data class PluginTraceEntry(
    val pluginId: String,
    val stage: PluginStage,
    val executionMode: PluginExecutionMode,
    val status: PluginTraceStatus,
    val durationMillis: Long,
    val detail: String? = null
)

data class PluginPipelineResult(
    val enrichedNotification: NormalizedNotification,
    val attributes: Map<String, String>,
    val decision: NotificationDecision,
    val winningPluginId: String,
    val traces: List<PluginTraceEntry>
)

data class PluginRuntimeConfig(
    val enabledOverrides: Map<String, Boolean> = emptyMap(),
    val priorityOverrides: Map<String, Int> = emptyMap()
) {
    fun isEnabled(metadata: PluginMetadata): Boolean {
        if (!metadata.canDisable) return true
        return enabledOverrides[metadata.id] ?: metadata.defaultEnabled
    }

    fun effectivePriority(metadata: PluginMetadata): Int =
        priorityOverrides[metadata.id] ?: metadata.priority
}
