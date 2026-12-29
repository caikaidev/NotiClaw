package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.notification.ContentCompleteness
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus

enum class TruncationReason {
    OBSERVATION_FLAG,
    TRAILING_ELLIPSIS,
    TRAILING_MORE_PROMPT,
    LENGTH_THRESHOLD,
    UNCLOSED_PUNCTUATION,
    DANGLING_CONNECTOR_OR_WORD
}

data class TruncationAnalysis(
    val isTruncated: Boolean,
    val reasons: Set<TruncationReason> = emptySet(),
    val cleanedFragment: String = ""
)

/**
 * Pure-Kotlin detector for system-truncated notifications (ellipsis endings, OEM "view more"
 * suffixes, length caps without terminal punctuation, unclosed brackets/quotes, and dangling
 * connectors/words).
 *
 * Designed to fail open on empty or malformed input without throwing.
 */
object EarTruncationDetector {

    private val TRAILING_ELLIPSIS_REGEX = Regex(
        """(?:\.{2,}|…+|⋯+|。{2,}|·{3,})\s*["'”’)\]】」』》]*$"""
    )

    private val TRAILING_MORE_PROMPT_REGEX = Regex(
        """(?:\s*[(\[（【]?\s*(?:\.{2,}|…+)?\s*(?:查看更多|展开全文|查看全文|点击查看|点击展开|阅读全文|展开更多|查看详情|view\s+more|read\s+more|see\s+more|show\s+more|tap\s+to\s+view|tap\s+to\s+read|click\s+to\s+view|continued)\s*[)\]）】>›]*)$""",
        RegexOption.IGNORE_CASE
    )

    private val TRAILING_NON_TERMINAL_PUNCT = Regex("""[,，、:：;；\-—–/]+$""")

    private val TERMINAL_SENTENCE_END = Regex("""[.!?。！？]\s*["'”’)\]】」』》]*$""")

    private val TRAILING_ASCII_WORD = Regex("""([A-Za-z]+)$""")

    private val PAIRED_DELIMITERS: List<Pair<Char, Char>> = listOf(
        '(' to ')',
        '（' to '）',
        '[' to ']',
        '【' to '】',
        '「' to '」',
        '『' to '』',
        '《' to '》',
        '“' to '”'
    )

    private val DANGLING_ENGLISH_WORDS = setOf(
        "and", "or", "but", "because", "although", "regarding", "concerning",
        "the", "a", "an", "of", "with", "from", "into", "their", "our", "your", "whose"
    )

    private val DANGLING_CHINESE_ENDINGS = listOf(
        "以及", "或者", "并且", "但是", "因为", "如果", "由于", "关于", "正在", "预计", "请于",
        "的", "和", "与", "及", "并", "且", "但", "而", "把", "被", "将", "向", "从", "对", "在"
    )

    private val MULTI_SPACE = Regex("""\s+""")

    fun detect(
        notification: NormalizedNotification,
        primaryBody: String,
        usedBigText: Boolean
    ): TruncationAnalysis {
        val textAnalysis = detectText(rawText = primaryBody, observationPossiblyTruncated = false)
        val observationFlagged = notification.observation.possiblyTruncated ||
            notification.observation.status == ObservationStatus.POSSIBLY_TRUNCATED ||
            notification.observation.completeness == ContentCompleteness.POSSIBLY_TRUNCATED ||
            notification.observation.completeness == ContentCompleteness.KNOWN_TRUNCATED

        if (!observationFlagged) {
            return textAnalysis
        }

        // Android notifications frequently truncate EXTRA_TEXT while EXTRA_BIG_TEXT is complete.
        // If we selected a substantially longer bigText that itself shows no truncation signals,
        // do not let the short preview's ellipsis mark the complete bigText as truncated.
        val previewLen = notification.body?.trim()?.length ?: 0
        val bigTextCoversPreview = usedBigText &&
            !textAnalysis.isTruncated &&
            primaryBody.trim().length > previewLen + BIG_TEXT_COMPLETENESS_MARGIN &&
            hasTerminalPunctuation(primaryBody.trim())

        if (bigTextCoversPreview) {
            return textAnalysis
        }

        val combinedReasons = textAnalysis.reasons + TruncationReason.OBSERVATION_FLAG
        return TruncationAnalysis(
            isTruncated = true,
            reasons = combinedReasons,
            cleanedFragment = stripTrailingTruncationMarkers(primaryBody)
        )
    }

    fun detectText(
        rawText: String?,
        observationPossiblyTruncated: Boolean = false
    ): TruncationAnalysis {
        val trimmed = rawText?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return TruncationAnalysis(isTruncated = false)
        }

        val reasons = linkedSetOf<TruncationReason>()

        if (observationPossiblyTruncated) {
            reasons += TruncationReason.OBSERVATION_FLAG
        }

        if (TRAILING_MORE_PROMPT_REGEX.containsMatchIn(trimmed)) {
            reasons += TruncationReason.TRAILING_MORE_PROMPT
        }

        if (hasTrailingEllipsis(trimmed)) {
            reasons += TruncationReason.TRAILING_ELLIPSIS
        }

        if (hasUnclosedPunctuation(trimmed)) {
            reasons += TruncationReason.UNCLOSED_PUNCTUATION
        }

        if (exceedsLengthThresholdWithoutTerminal(trimmed)) {
            reasons += TruncationReason.LENGTH_THRESHOLD
        }

        if (hasDanglingConnectorOrWord(trimmed)) {
            reasons += TruncationReason.DANGLING_CONNECTOR_OR_WORD
        }

        return TruncationAnalysis(
            isTruncated = reasons.isNotEmpty(),
            reasons = reasons,
            cleanedFragment = stripTrailingTruncationMarkers(trimmed)
        )
    }

    fun hasTrailingEllipsis(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        return TRAILING_ELLIPSIS_REGEX.containsMatchIn(trimmed)
    }

    /**
     * Strips trailing truncation markers (ellipsis, "view more" / "查看更多", dangling punctuation,
     * unclosed trailing brackets/quotes, and dangling English/Chinese connectors) so fallback
     * templates and prompts start from a clean text fragment.
     */
    fun stripTrailingTruncationMarkers(rawText: String): String {
        var text = rawText.trim()
        if (text.isEmpty()) return ""

        // Repeatedly strip trailing "more" prompts and ellipses (e.g. "... 查看更多").
        repeat(3) {
            val before = text
            text = TRAILING_MORE_PROMPT_REGEX.replace(text, "").trim()
            text = TRAILING_ELLIPSIS_REGEX.replace(text, "").trim()
            text = TRAILING_NON_TERMINAL_PUNCT.replace(text, "").trim()
            if (text == before) return@repeat
        }

        // Remove unclosed trailing opening delimiters like "Meeting (" or "Update: \"".
        text = text.trimEnd('(', '（', '[', '【', '「', '『', '《', '“', '"', ' ')
        text = TRAILING_NON_TERMINAL_PUNCT.replace(text, "").trim()
        return MULTI_SPACE.replace(text, " ").trim()
    }

    internal fun hasUnclosedPunctuation(text: String): Boolean {
        for ((open, close) in PAIRED_DELIMITERS) {
            var depth = 0
            for (ch in text) {
                if (ch == open) {
                    depth++
                } else if (ch == close && depth > 0) {
                    depth--
                }
            }
            if (depth > 0) return true
        }
        // Straight ASCII double quote: odd count indicates an unclosed quote.
        val doubleQuotes = text.count { it == '"' }
        if (doubleQuotes % 2 == 1) return true
        return false
    }

    internal fun exceedsLengthThresholdWithoutTerminal(text: String): Boolean {
        if (hasTerminalPunctuation(text)) return false
        val cjkCount = ChineseCorpusProcessor.countCjkChars(text)
        if (cjkCount >= CJK_MIN_CHARS_FOR_THRESHOLD && text.length >= CJK_LENGTH_THRESHOLD) {
            return true
        }
        return text.length >= LATIN_LENGTH_THRESHOLD
    }

    internal fun hasDanglingConnectorOrWord(text: String): Boolean {
        if (TRAILING_NON_TERMINAL_PUNCT.containsMatchIn(text)) {
            return true
        }
        if (hasTerminalPunctuation(text)) return false

        val words = text.split(MULTI_SPACE).filter(String::isNotEmpty)
        if (words.size >= MIN_WORDS_FOR_ENGLISH_DANGLING) {
            val lastWord = TRAILING_ASCII_WORD.find(text)?.groupValues?.get(1)?.lowercase()
            if (lastWord != null && lastWord in DANGLING_ENGLISH_WORDS) {
                return true
            }
        }

        val cjkCount = ChineseCorpusProcessor.countCjkChars(text)
        if (cjkCount >= MIN_CJK_FOR_DANGLING) {
            if (DANGLING_CHINESE_ENDINGS.any { text.endsWith(it) }) {
                return true
            }
        }
        return false
    }

    private fun hasTerminalPunctuation(text: String): Boolean =
        TERMINAL_SENTENCE_END.containsMatchIn(text)

    const val CJK_LENGTH_THRESHOLD = 48
    const val CJK_MIN_CHARS_FOR_THRESHOLD = 16
    const val LATIN_LENGTH_THRESHOLD = 120
    private const val MIN_WORDS_FOR_ENGLISH_DANGLING = 4
    private const val MIN_CJK_FOR_DANGLING = 6
    private const val BIG_TEXT_COMPLETENESS_MARGIN = 10
}
