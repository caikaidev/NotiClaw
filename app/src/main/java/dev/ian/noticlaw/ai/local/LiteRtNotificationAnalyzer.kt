package dev.ian.noticlaw.ai.local

import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules

data class HealthCheckGenerationResult(
    val output: String,
    val diagnostics: String? = null
)

interface LiteRtEngine {
    /** A model is installed; says nothing about whether it is loaded in memory. */
    val isReady: Boolean

    /** The model is loaded, so the next call does not pay the cold engine start. */
    val isLoaded: Boolean
        get() = isReady
    val activeBackendName: String?
        get() = null
    val backendFallbackReason: String?
        get() = null

    suspend fun generate(prompt: String): String

    /**
     * Runs the synthetic health-check prompt and returns both the raw output and
     * diagnostic metadata (execution mode, token counts, streamed chunk count,
     * channels, and rendered template tail) to pinpoint on-device model issues.
     * Must only be called with the hardcoded health-check prompt, never real notifications.
     */
    suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
        HealthCheckGenerationResult(output = generate(prompt))

    /**
     * Runs freeform generation without the notification-classification regex constraint,
     * used for local structured tasks such as VocalLab corpus synthesis.
     */
    suspend fun generateFreeform(prompt: String, maxOutputTokens: Int = 512): String =
        generate(prompt)

    /**
     * Called when an inference request timed out. Native generation may still be
     * running in the background, so implementations should defer any cleanup until
     * the next [generate] call rather than touching the live engine here.
     */
    fun markInferenceTimedOut() {}

    /**
     * Loads the model ahead of the first notification. Returns true once the engine
     * is loaded. Safe to call repeatedly; a loaded engine is reused.
     */
    suspend fun warmUp(): Boolean = isLoaded

    /** Releases the loaded model and native resources, e.g. under memory pressure. */
    suspend fun release() {}
}

class UnavailableLiteRtEngine : LiteRtEngine {
    override val isReady: Boolean = false

    override suspend fun generate(prompt: String): String {
        error("No compatible local model has been imported.")
    }
}

class LiteRtNotificationAnalyzer(
    private val engine: LiteRtEngine,
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val responseParser: ModelResponseParser = ModelResponseParser()
) : NotificationAnalyzer {
    override suspend fun analyze(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): AnalysisResult {
        check(engine.isReady) { "Local model engine is unavailable." }
        return responseParser.parse(engine.generate(promptBuilder.build(notification, rules)))
    }
}

class PromptBuilder(
    private val maxInputCharacters: Int = 4_000
) {
    fun build(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): String {
        val userRules = rules.semanticRules.joinToString("\n") { "- $it" }
            .ifBlank { "- No semantic rules configured." }
        val content = notification.displayContent().truncateHeadAndTail(maxInputCharacters)
        return """
            You classify Android notifications. Never infer missing content.
            Do not think, do not use <think> tags, output only the answer.
            Return exactly four lines:
            PRIORITY: HIGH|NORMAL|LOW
            SUMMARY: one short sentence or NONE
            CONFIDENCE: 0.0 to 1.0
            REASON: one short sentence

            User rules:
            $userRules

            App: ${notification.appName ?: notification.packageName}
            Title: ${notification.displayTitle() ?: "[not available]"}
            Observation: ${notification.observation.status}
            Content:
            $content
        """.trimIndent()
    }

    private fun String.truncateHeadAndTail(limit: Int): String {
        if (length <= limit) {
            return this
        }
        val half = (limit - TRUNCATION_MARKER.length) / 2
        return take(half) + TRUNCATION_MARKER + takeLast(half)
    }

    private companion object {
        const val TRUNCATION_MARKER = "\n[NOTICLAW_INPUT_TRUNCATED]\n"
    }
}

class ModelResponseParser {
    fun parse(response: String): AnalysisResult {
        val values = stripThinking(response).lineSequence()
            .mapNotNull { rawLine ->
                val line = rawLine.trim()
                    .removePrefix("-")
                    .removePrefix("*")
                    .trim()
                val separator = line.indexOfFirst { it == ':' || it == '：' }
                if (separator <= 0) {
                    null
                } else {
                    val key = line.substring(0, separator)
                        .replace("*", "")
                        .replace("`", "")
                        .trim()
                        .uppercase()
                    val value = line.substring(separator + 1)
                        .trim()
                        .removePrefix("**")
                        .trim()
                        .removeSurrounding("**")
                        .removeSurrounding("`")
                        .trim()
                    if (key.isEmpty()) null else key to value
                }
            }
            .toMap()
        val priority = runCatching {
            Priority.valueOf(requireNotNull(values["PRIORITY"]).uppercase())
        }.getOrElse { error("Local model returned an invalid priority.") }
        val confidence = values["CONFIDENCE"]?.toFloatOrNull()
            ?: error("Local model returned invalid confidence.")
        return AnalysisResult(
            priority = priority,
            summary = values["SUMMARY"]?.takeUnless { it.equals("NONE", ignoreCase = true) },
            confidence = confidence,
            reason = values["REASON"],
            source = DecisionSource.LOCAL_MODEL
        )
    }

    private fun stripThinking(response: String): String {
        var text = THINK_BLOCK_REGEX.replace(response, "")
        val unclosedThink = text.indexOf(THINK_OPEN_TAG, ignoreCase = true)
        if (unclosedThink >= 0) {
            text = text.substring(0, unclosedThink)
        }
        return text.trim()
    }

    private companion object {
        const val THINK_OPEN_TAG = "<think>"
        val THINK_BLOCK_REGEX = Regex(
            "<think>.*?</think>",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
    }
}
