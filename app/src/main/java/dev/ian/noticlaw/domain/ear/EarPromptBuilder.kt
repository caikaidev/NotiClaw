package dev.ian.noticlaw.domain.ear

/**
 * Builds concise prompts for natural spoken English translation and truncated-notification
 * understanding, and strictly validates LLM responses so Chinese characters never leak
 * into English speech.
 */
object EarPromptBuilder {

    fun buildTranslationPrompt(sanitizedText: String): String {
        val bounded = sanitizedText.trim().take(MAX_INPUT_CHARS)
        return buildString {
            appendLine("Translate the following notification message into natural, concise spoken English.")
            appendLine("Rules:")
            appendLine("- Output ONLY one complete English sentence (maximum 20 words).")
            appendLine("- NEVER output Chinese characters or mixed-language text.")
            appendLine("- No quotes, no explanations, no labels, no markdown.")
            appendLine("- If the message is long, summarize the main point in one natural spoken sentence.")
            appendLine("Message: $bounded")
            append("English:")
        }
    }

    fun buildTruncatedUnderstandingPrompt(
        sourceLabel: String?,
        sanitizedTitle: String?,
        sanitizedContext: String?,
        sanitizedFragment: String,
        reasons: Set<TruncationReason>
    ): String {
        val boundedFragment = sanitizedFragment.trim().take(MAX_INPUT_CHARS)
        val boundedTitle = sanitizedTitle?.trim()?.take(MAX_META_CHARS)?.takeIf(String::isNotEmpty)
        val boundedContext = sanitizedContext?.trim()?.take(MAX_CONTEXT_CHARS)?.takeIf(String::isNotEmpty)
        val boundedSource = sourceLabel?.trim()?.take(MAX_META_CHARS)?.takeIf(String::isNotEmpty) ?: "Unknown"
        val reasonSummary = reasons
            .map { reason ->
                when (reason) {
                    TruncationReason.OBSERVATION_FLAG -> "flagged truncated by OS"
                    TruncationReason.TRAILING_ELLIPSIS -> "cut off with ellipsis"
                    TruncationReason.TRAILING_MORE_PROMPT -> "cut off with view-more suffix"
                    TruncationReason.LENGTH_THRESHOLD -> "hit notification length cap"
                    TruncationReason.UNCLOSED_PUNCTUATION -> "unclosed bracket or quote"
                    TruncationReason.DANGLING_CONNECTOR_OR_WORD -> "cut off mid-clause"
                }
            }
            .joinToString(", ")
            .ifEmpty { "possibly truncated" }

        return buildString {
            appendLine("You prepare a single spoken English headphone briefing for a truncated notification.")
            appendLine("Rules:")
            appendLine("- Understand the message using ONLY the provided source, title, context, and fragment.")
            appendLine("- NEVER invent, guess, or fabricate missing details (no guessed times, names, amounts, or outcomes).")
            appendLine("- If the core point is clear, write ONE complete, natural spoken English sentence (maximum 22 words).")
            appendLine("- If essential details were cut off and cannot be completed safely, announce it explicitly as incomplete, e.g. \"Incomplete message from $boundedSource about ...\" using only known facts.")
            appendLine("- Output ONLY the English sentence. NEVER output Chinese characters, ellipses, quotes, labels, or markdown.")
            appendLine("Source: $boundedSource")
            if (boundedTitle != null) {
                appendLine("Title: $boundedTitle")
            }
            if (boundedContext != null) {
                appendLine("Context: $boundedContext")
            }
            appendLine("Truncation signal: $reasonSummary")
            appendLine("Message fragment: $boundedFragment")
            append("English briefing:")
        }
    }

    private const val MAX_INPUT_CHARS = 180
    private const val MAX_META_CHARS = 60
    private const val MAX_CONTEXT_CHARS = 120
}

object EarTranslationParser {
    private val THINK_BLOCK = Regex("""<think>.*?</think>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val UNCLOSED_THINK = Regex("""<think>.*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PREFIX_LABEL = Regex(
        """^(?:english\s+briefing|spoken\s+english|english|translation|output|briefing|summary)\s*:\s*""",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE = Regex("""\s+""")

    fun parse(
        rawOutput: String,
        rejectTrailingEllipsis: Boolean = false
    ): String? {
        var cleaned = THINK_BLOCK.replace(rawOutput, "")
        cleaned = UNCLOSED_THINK.replace(cleaned, "")
        cleaned = cleaned
            .lineSequence()
            .map(String::trim)
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            .orEmpty()
        cleaned = PREFIX_LABEL.replace(cleaned, "")
        cleaned = cleaned.trim().trim('"', '\'', '“', '”', '`')
        cleaned = MULTI_SPACE.replace(cleaned, " ").trim()
        if (cleaned.isEmpty()) return null
        if (!EarLanguageGuard.isSafeEnglishSpeech(cleaned)) return null
        if (rejectTrailingEllipsis && EarTruncationDetector.hasTrailingEllipsis(cleaned)) return null
        return EarTemplateFormatter.clampWords(cleaned, EarTemplateFormatter.MAX_SPOKEN_WORDS)
    }
}
