package dev.ian.noticlaw.domain.analyzer

enum class Priority {
    HIGH,
    NORMAL,
    LOW
}

enum class DecisionSource {
    HARD_RULE,
    LOCAL_MODEL,
    REMOTE_MODEL,
    DEFAULT
}

data class AnalysisResult(
    val priority: Priority,
    val summary: String?,
    val confidence: Float,
    val reason: String?,
    val source: DecisionSource
)

enum class ActionDirective {
    KEEP,
    RE_NOTIFY,
    DISMISS,
    FORWARD
}

data class NotificationDecision(
    val priority: Priority,
    val summary: String?,
    val confidence: Float,
    val reason: String,
    val source: DecisionSource,
    val action: ActionDirective,
    val fallbackReason: String? = null,
    val modelDurationMillis: Long? = null,
    /** The model was not awaited; its verdict is filled in later by [DeferredModelAnalyzer]. */
    val modelDeferred: Boolean = false
)
