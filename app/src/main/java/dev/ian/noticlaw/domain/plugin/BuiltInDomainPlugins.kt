package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.domain.analyzer.DecisionMerger
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleDecision
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import kotlinx.coroutines.TimeoutCancellationException
import timber.log.Timber

/**
 * Serial pre-processing plugin that strips invisible zero-width formatting marks and
 * collapses redundant horizontal whitespace while strictly preserving observation safety.
 */
class TextNormalizerEnricherPlugin : EnricherPlugin {
    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "Text Normalizer",
        description = "Cleans zero-width marks and redundant whitespace before matching.",
        stage = PluginStage.ENRICH,
        executionMode = PluginExecutionMode.SERIAL,
        priority = 10,
        timeoutMillis = 1_000L,
        canDisable = true,
        defaultEnabled = true
    )

    override suspend fun enrich(context: EnrichContext): EnrichOutcome {
        val src = context.notification
        if (!src.eligibility.mayClassify) {
            return EnrichOutcome(
                notification = src,
                detail = "Unchanged (ineligible observation)"
            )
        }
        val cleanedTitle = src.title?.let(::cleanText)
        val cleanedTitleBig = src.titleBig?.let(::cleanText)
        val cleanedBody = src.body?.let(::cleanText)
        val cleanedBigText = src.bigText?.let(::cleanText)
        val changed = cleanedTitle != src.title ||
            cleanedTitleBig != src.titleBig ||
            cleanedBody != src.body ||
            cleanedBigText != src.bigText

        if (!changed) {
            return EnrichOutcome(notification = src, detail = "No normalization needed")
        }
        val updated = src.copy(
            title = cleanedTitle,
            titleBig = cleanedTitleBig,
            body = cleanedBody,
            bigText = cleanedBigText
        )
        return EnrichOutcome(
            notification = updated,
            attributes = mapOf(ATTR_TEXT_NORMALIZED to "true"),
            detail = "Normalized invisible marks / whitespace"
        )
    }

    private fun cleanText(input: String): String =
        input
            .replace(ZERO_WIDTH_REGEX, "")
            .replace(HORIZONTAL_SPACE_REGEX, " ")
            .trim()

    companion object {
        const val PLUGIN_ID = "text_normalizer_enricher"
        const val ATTR_TEXT_NORMALIZED = "text_normalized"
        private val ZERO_WIDTH_REGEX = Regex("[\u200B-\u200D\uFEFF]")
        private val HORIZONTAL_SPACE_REGEX = Regex("[\\t\\u00A0 ]{2,}")
    }
}

/**
 * High-priority serial decision plugin wrapping [FastRuleEngine].
 * When a deterministic rule matches, it short-circuits downstream decision plugins (e.g., AI).
 */
class FastRuleDecisionPlugin(
    private val ruleEngine: FastRuleEngine = FastRuleEngine(),
    private val merger: DecisionMerger = DecisionMerger()
) : DecisionPlugin {
    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "Fast Rule Engine",
        description = "Evaluates explicit deterministic rules first and short-circuits AI on match.",
        stage = PluginStage.DECISION,
        executionMode = PluginExecutionMode.SERIAL,
        priority = 10,
        timeoutMillis = 1_500L,
        canDisable = true,
        defaultEnabled = true
    )

    override suspend fun decide(context: DecisionContext): DecisionPluginOutcome {
        val ruleDecision = ruleEngine.evaluate(context.notification, context.rules)
        return if (ruleDecision is RuleDecision.Matched) {
            val merged = merger.merge(context.notification, ruleDecision, null)
            DecisionPluginOutcome.Decided(
                decision = merged,
                shortCircuit = true,
                detail = "Matched rule '${ruleDecision.ruleId}'"
            )
        } else {
            DecisionPluginOutcome.Pass("No deterministic rule matched")
        }
    }

    companion object {
        const val PLUGIN_ID = "fast_rule_decision"
    }
}

/**
 * Serial decision plugin wrapping local/remote [NotificationAnalyzer] through
 * [InferenceScheduler] so on-device inference stays strictly serialized.
 *
 * A cold local model takes longer to load than the inference budget, so when it is
 * not loaded yet (or [modelWaitBypass] names a reason, e.g. a charge notice) the
 * plugin returns the rule result at once with [NotificationDecision.modelDeferred]
 * set; the caller hands the notification to [DeferredModelAnalyzer].
 */
class AiModelDecisionPlugin(
    private val analyzer: NotificationAnalyzer,
    private val scheduler: InferenceScheduler,
    private val merger: DecisionMerger = DecisionMerger(),
    private val onInferenceTimeout: () -> Unit = {},
    private val isModelLoaded: () -> Boolean = { true },
    private val onModelCold: () -> Unit = {},
    private val modelWaitBypass: (NormalizedNotification) -> String? = { null }
) : DecisionPlugin {
    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "AI Semantic Analyzer",
        description = "Classifies ambiguous notifications with the on-device or remote model.",
        stage = PluginStage.DECISION,
        executionMode = PluginExecutionMode.SERIAL,
        priority = 20,
        timeoutMillis = PluginMetadata.AI_DECISION_TIMEOUT_MILLIS,
        canDisable = true,
        defaultEnabled = true
    )

    override suspend fun decide(context: DecisionContext): DecisionPluginOutcome {
        val notification = context.notification
        val rules = context.rules
        if (!rules.analysisEnabled) {
            return DecisionPluginOutcome.Decided(
                decision = merger.analysisDisabled(),
                shortCircuit = true,
                detail = "App monitoring disabled"
            )
        }
        if (!notification.eligibility.mayClassify) {
            return DecisionPluginOutcome.Decided(
                decision = merger.merge(notification, RuleDecision.NoMatch, null),
                shortCircuit = true,
                detail = "Observation ineligible for AI"
            )
        }
        if (rules.semanticRules.isEmpty()) {
            return DecisionPluginOutcome.Decided(
                decision = merger.noSemanticRuleConfigured(),
                shortCircuit = true,
                detail = "No semantic rule configured"
            )
        }

        val bypassReason = runCatching { modelWaitBypass(notification) }.getOrNull()
        if (bypassReason != null) {
            if (!isModelLoaded()) onModelCold()
            return deferred("$DEFERRED_BYPASS_PREFIX$bypassReason")
        }
        if (!isModelLoaded()) {
            onModelCold()
            return deferred(DEFERRED_COLD_REASON)
        }

        var modelDurationMillis: Long? = null
        val modelResult = scheduler.run {
            val startedAt = System.nanoTime()
            try {
                analyzer.analyze(notification, rules)
            } finally {
                modelDurationMillis = (System.nanoTime() - startedAt) / 1_000_000L
            }
        }
        val timedOut = modelResult.exceptionOrNull() is TimeoutCancellationException
        if (timedOut) {
            onInferenceTimeout()
            Timber.w(
                "event=model_timeout_fallback key=%s timeoutMs=%d",
                notification.key,
                scheduler.inferenceTimeout
            )
        }
        val merged = merger
            .merge(notification, RuleDecision.NoMatch, modelResult)
            .copy(modelDurationMillis = modelDurationMillis)
        val decision = if (timedOut) {
            merged.copy(fallbackReason = DecisionMerger.modelTimeoutReason(scheduler.inferenceTimeout))
        } else {
            merged
        }

        return DecisionPluginOutcome.Decided(
            decision = decision,
            shortCircuit = true,
            detail = decision.fallbackReason ?: "${decision.source.name}:${decision.priority.name}"
        )
    }

    private fun deferred(reason: String) = DecisionPluginOutcome.Decided(
        decision = merger.modelDeferred(reason),
        shortCircuit = true,
        detail = reason
    )

    companion object {
        const val PLUGIN_ID = "ai_model_decision"
        const val DEFERRED_COLD_REASON =
            "Local model is still loading; decided by rules, model verdict follows in the background."
        const val DEFERRED_BYPASS_PREFIX = "Model not awaited (rule hit): "
    }
}
