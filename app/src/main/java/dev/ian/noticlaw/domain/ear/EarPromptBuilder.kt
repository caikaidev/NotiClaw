package dev.ian.noticlaw.domain.ear

import org.json.JSONObject

/**
 * Builds concise prompts for natural A2-B1 spoken English learning rewrites and
 * truncated-notification understanding, and strictly validates LLM responses so
 * Chinese characters or redaction placeholders never leak into English speech.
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

    /**
     * Learning Broadcast Mode prompt: understand the notification first, then rewrite into
     * 1-2 natural everyday A2-B1 English sentences (replacing hard/formal words with simple
     * common words and simple sentence structures — never literal translation) plus 1-3 key phrases.
     */
    fun buildLearningRewritePrompt(
        sanitizedText: String,
        sourceAppLabel: String? = null
    ): String {
        val bounded = sanitizedText.trim().take(MAX_INPUT_CHARS)
        val appHint = sourceAppLabel?.trim()?.take(MAX_META_CHARS)?.takeIf(String::isNotEmpty)
        return buildString {
            appendLine("Rewrite the meaning of this phone notification into natural everyday English for an A2-B1 English learner.")
            appendLine("Rules:")
            appendLine("- Understand the real meaning first; do NOT translate word-for-word.")
            appendLine("- Write 1 or 2 short, natural spoken sentences (10 to 28 words total).")
            appendLine("- Use everyday A2-B1 vocabulary only. Replace rare, formal, or hard words with simple common words.")
            appendLine("- Use simple sentence patterns (short clear clauses).")
            appendLine("- NEVER output Chinese characters, brackets like [PHONE] or [ADDRESS], quotes, or markdown.")
            appendLine("- If the input has masked tags like [AMOUNT], [NAME], [ADDRESS], or [PHONE], refer to them naturally in simple words (e.g. 'your order', 'a friend', 'your place') without guessing real values.")
            appendLine("- Pick 1 to 3 useful short key phrases (2 to 4 words each) from your sentence.")
            appendLine("Output ONLY these two lines:")
            appendLine("SENTENCE: <1-2 simple natural English sentences>")
            appendLine("PHRASES: <phrase 1> | <phrase 2>")
            if (appHint != null) {
                appendLine("App: $appHint")
            }
            appendLine("Message: $bounded")
            append("SENTENCE:")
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
        val reasonSummary = formatReasons(reasons)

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

    fun buildTruncatedLearningPrompt(
        sourceLabel: String?,
        sanitizedTitle: String?,
        sanitizedContext: String?,
        sanitizedFragment: String,
        reasons: Set<TruncationReason>
    ): String {
        val boundedFragment = sanitizedFragment.trim().take(MAX_INPUT_CHARS)
        val boundedTitle = sanitizedTitle?.trim()?.take(MAX_META_CHARS)?.takeIf(String::isNotEmpty)
        val boundedContext = sanitizedContext?.trim()?.take(MAX_CONTEXT_CHARS)?.takeIf(String::isNotEmpty)
        val boundedSource = sourceLabel?.trim()?.take(MAX_META_CHARS)?.takeIf(String::isNotEmpty) ?: "your phone"
        val reasonSummary = formatReasons(reasons)

        return buildString {
            appendLine("Rewrite this cut-off notification into simple A2-B1 spoken English for an English learner.")
            appendLine("Rules:")
            appendLine("- Use ONLY the given facts. NEVER guess missing times, names, amounts, or details.")
            appendLine("- Write 1 or 2 short, simple A2-B1 English sentences (maximum 26 words total).")
            appendLine("- If key information is missing, say clearly to check the phone (e.g. 'You have a partial update from $boundedSource about ... Please check your phone.').")
            appendLine("- NEVER output Chinese characters, ellipses, brackets like [PHONE], quotes, or markdown.")
            appendLine("Output ONLY these two lines:")
            appendLine("SENTENCE: <1-2 simple natural English sentences>")
            appendLine("PHRASES: <phrase 1> | <phrase 2>")
            appendLine("Source: $boundedSource")
            if (boundedTitle != null) {
                appendLine("Title: $boundedTitle")
            }
            if (boundedContext != null) {
                appendLine("Context: $boundedContext")
            }
            appendLine("Truncation signal: $reasonSummary")
            appendLine("Fragment: $boundedFragment")
            append("SENTENCE:")
        }
    }

    private fun formatReasons(reasons: Set<TruncationReason>): String = reasons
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

    private const val MAX_INPUT_CHARS = 180
    private const val MAX_META_CHARS = 60
    private const val MAX_CONTEXT_CHARS = 120
}

object EarTranslationParser {
    private val THINK_BLOCK = Regex("""<think>.*?</think>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val UNCLOSED_THINK = Regex("""<think>.*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val PREFIX_LABEL = Regex(
        """^(?:english\s+briefing|spoken\s+english|english|translation|output|briefing|summary|sentence)\s*:\s*""",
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

/**
 * Parses A2-B1 learning rewrite outputs (`SENTENCE:` / `PHRASES:`, JSON, or plain 1-2 English
 * sentences), strictly enforcing zero CJK, rejecting leaked redaction tags, clamping to at most
 * 2 concise sentences, and guaranteeing useful key phrases via [EarKeyPhraseExtractor].
 */
object EarLearningRewriteParser {
    private val THINK_BLOCK = Regex("""<think>.*?</think>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val UNCLOSED_THINK = Regex("""<think>.*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CODE_FENCE = Regex("""```(?:json|text)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE)
    private val SENTENCE_LABEL = Regex("""^(?:sentence|english(?:\s+briefing)?|rewrite|output|summary)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val PHRASES_LABEL = Regex("""^(?:key\s*phrases?|phrases?)\s*:\s*""", RegexOption.IGNORE_CASE)
    private val REDACTION_TOKEN = Regex("""\[(?:PHONE|AMOUNT|NAME|ADDRESS|CODE|NUMBER|ID|LINK|EMAIL)]""", RegexOption.IGNORE_CASE)
    private val SENTENCE_SPLIT = Regex("""(?<=[.!?])\s+""")
    private val MULTI_SPACE = Regex("""\s+""")

    fun parse(
        rawOutput: String,
        rejectTrailingEllipsis: Boolean = false
    ): LearningRewriteOutput? {
        var cleaned = THINK_BLOCK.replace(rawOutput, "")
        cleaned = UNCLOSED_THINK.replace(cleaned, "").trim()
        if (cleaned.isEmpty()) return null

        CODE_FENCE.find(cleaned)?.let { match ->
            cleaned = match.groupValues[1].trim()
        }

        // 1. Try JSON object if the model responded with JSON.
        if (cleaned.startsWith("{")) {
            parseJson(cleaned, rejectTrailingEllipsis)?.let { return it }
        }

        // 2. Parse SENTENCE: / PHRASES: lines or plain 1-2 sentence text.
        val lines = cleaned.lineSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .toList()
        if (lines.isEmpty()) return null

        var sentenceRaw: String? = null
        val phrasesRaw = mutableListOf<String>()

        for (line in lines) {
            when {
                PHRASES_LABEL.containsMatchIn(line) -> {
                    val body = PHRASES_LABEL.replace(line, "").trim()
                    phrasesRaw += splitPhrases(body)
                }
                SENTENCE_LABEL.containsMatchIn(line) -> {
                    val body = SENTENCE_LABEL.replace(line, "").trim()
                    if (body.isNotEmpty() && sentenceRaw == null) {
                        sentenceRaw = body
                    }
                }
                sentenceRaw == null -> {
                    sentenceRaw = line
                }
            }
        }

        return finalizeOutput(
            rawSentence = sentenceRaw.orEmpty(),
            rawPhrases = phrasesRaw,
            rejectTrailingEllipsis = rejectTrailingEllipsis
        )
    }

    private fun parseJson(
        jsonText: String,
        rejectTrailingEllipsis: Boolean
    ): LearningRewriteOutput? {
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val sentence = obj.optString("sentence")
            .ifBlank { obj.optString("english") }
            .ifBlank { obj.optString("englishText") }
        val phrases = buildList {
            val arr = obj.optJSONArray("phrases") ?: obj.optJSONArray("keyPhrases")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optString(i, "").trim().takeIf(String::isNotEmpty)?.let(::add)
                }
            }
        }
        return finalizeOutput(sentence, phrases, rejectTrailingEllipsis)
    }

    private fun finalizeOutput(
        rawSentence: String,
        rawPhrases: List<String>,
        rejectTrailingEllipsis: Boolean
    ): LearningRewriteOutput? {
        var sentence = SENTENCE_LABEL.replace(rawSentence.trim(), "")
            .trim()
            .trim('"', '\'', '“', '”', '`')
        sentence = MULTI_SPACE.replace(sentence, " ").trim()
        if (sentence.isEmpty()) return null
        if (REDACTION_TOKEN.containsMatchIn(sentence)) return null
        if (!EarLanguageGuard.isSafeEnglishSpeech(sentence)) return null
        if (rejectTrailingEllipsis && EarTruncationDetector.hasTrailingEllipsis(sentence)) return null

        // Keep at most 2 concise A2-B1 sentences and bound total word count.
        val sentences = SENTENCE_SPLIT.split(sentence)
            .map(String::trim)
            .filter(String::isNotEmpty)
            .take(MAX_LEARNING_SENTENCES)
        var bounded = sentences.joinToString(" ")
        bounded = EarTemplateFormatter.clampWords(bounded, EarTemplateFormatter.MAX_LEARNING_SPOKEN_WORDS)
        if (!EarLanguageGuard.isSafeEnglishSpeech(bounded)) return null
        if (bounded.last() !in setOf('.', '!', '?')) {
            bounded = "$bounded."
        }

        val phrases = EarKeyPhraseExtractor.sanitizeAndFill(
            sentence = bounded,
            candidatePhrases = rawPhrases.filterNot { REDACTION_TOKEN.containsMatchIn(it) }
        )
        return LearningRewriteOutput(
            sentence = bounded,
            keyPhrases = phrases
        )
    }

    private fun splitPhrases(raw: String): List<String> = raw
        .split('|', ';', '·', ',')
        .map { it.trim().trim('"', '\'', '“', '”', '`', '-', '•') }
        .filter(String::isNotEmpty)

    private const val MAX_LEARNING_SENTENCES = 2
}
