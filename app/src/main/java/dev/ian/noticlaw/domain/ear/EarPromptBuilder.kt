package dev.ian.noticlaw.domain.ear

/**
 * Builds concise prompts for natural spoken English translation and cleans LLM responses.
 */
object EarPromptBuilder {

    fun buildTranslationPrompt(sanitizedText: String): String {
        val bounded = sanitizedText.trim().take(MAX_INPUT_CHARS)
        return buildString {
            appendLine("Translate the following notification message into natural, concise spoken English.")
            appendLine("Rules:")
            appendLine("- Output ONLY the English sentence (maximum 20 words).")
            appendLine("- No quotes, no explanations, no labels, no markdown.")
            appendLine("- If the message is long, summarize the main point in one natural spoken sentence.")
            appendLine("Message: $bounded")
            append("English:")
        }
    }

    private const val MAX_INPUT_CHARS = 160
}

object EarTranslationParser {
    private val THINK_BLOCK = Regex("""<think>.*?</think>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val UNCLOSED_THINK = Regex("""<think>.*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PREFIX_LABEL = Regex("""^(?:english|translation|output|briefing)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE = Regex("""\s+""")

    fun parse(rawOutput: String): String? {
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
        val latinCount = cleaned.count { it in 'A'..'Z' || it in 'a'..'z' }
        if (latinCount < 2) return null
        return EarTemplateFormatter.clampWords(cleaned, EarTemplateFormatter.MAX_SPOKEN_WORDS)
    }
}
