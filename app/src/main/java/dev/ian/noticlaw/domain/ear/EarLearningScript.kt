package dev.ian.noticlaw.domain.ear

enum class SpeechSegmentKind {
    NORMAL,
    SLOW,
    KEY_PHRASE
}

data class SpeechSegment(
    val text: String,
    val speedMultiplier: Float = EarBriefingConfig.DEFAULT_SPEECH_RATE,
    val pauseAfterMillis: Long = 0L,
    val kind: SpeechSegmentKind = SpeechSegmentKind.NORMAL
)

/**
 * Parsed A2-B1 learning rewrite output consisting of 1-2 everyday English sentences
 * and 1-3 extracted key phrases for active listening reinforcement.
 */
data class LearningRewriteOutput(
    val sentence: String,
    val keyPhrases: List<String> = emptyList()
)

/**
 * Extracts high-value A2-B1 everyday phrases (phrasal verbs, collocations, useful chunks)
 * from an English sentence when an LLM does not supply key phrases or when using local templates.
 */
object EarKeyPhraseExtractor {

    private val KNOWN_USEFUL_PHRASES = listOf(
        "pick up",
        "on the way",
        "check your phone",
        "check the time",
        "check your schedule",
        "coming up soon",
        "running late",
        "let me know",
        "get ready",
        "stay safe",
        "on time",
        "right away",
        "take a look",
        "make sure",
        "get back to",
        "head out",
        "come home",
        "for dinner",
        "meeting update",
        "flight update",
        "train trip",
        "order update",
        "payment notice",
        "charge alert",
        "weather alert",
        "front gate",
        "parcel locker",
        "food delivery",
        "sounds good",
        "got it",
        "no problem",
        "almost there",
        "talk later",
        "wait a moment",
        "auto renewal",
        "payment failed"
    )

    private val STOP_WORDS = setOf(
        "a", "an", "the", "is", "are", "was", "were", "be", "am", "it", "this", "that",
        "i", "you", "he", "she", "we", "they", "your", "my", "our", "their", "its",
        "there", "here", "and", "or", "but", "so", "if", "of", "in", "on", "at", "to",
        "for", "from", "with", "by", "as", "please", "just", "very", "new", "message"
    )

    private val WORD_TOKEN = Regex("""[A-Za-z]+(?:'[A-Za-z]+)?""")

    fun sanitizeAndFill(
        sentence: String,
        candidatePhrases: List<String> = emptyList(),
        maxPhrases: Int = MAX_KEY_PHRASES
    ): List<String> {
        val cleaned = linkedSetOf<String>()
        for (raw in candidatePhrases) {
            val normalized = normalizePhrase(raw) ?: continue
            if (normalized.equals(sentence.trim().trimEnd('.', '!', '?'), ignoreCase = true)) continue
            cleaned += normalized
            if (cleaned.size >= maxPhrases) return cleaned.toList()
        }

        if (cleaned.isEmpty()) {
            cleaned.addAll(extract(sentence, maxPhrases))
        }
        return cleaned.take(maxPhrases)
    }

    fun extract(sentence: String, maxPhrases: Int = MAX_KEY_PHRASES): List<String> {
        if (!EarLanguageGuard.isSafeEnglishSpeech(sentence)) return emptyList()
        val lower = sentence.lowercase()
        val found = linkedSetOf<String>()

        for (phrase in KNOWN_USEFUL_PHRASES) {
            val regex = Regex("""\b${Regex.escape(phrase)}\b""")
            if (regex.containsMatchIn(lower)) {
                found += phrase
                if (found.size >= maxPhrases) return found.toList()
            }
        }

        if (found.isNotEmpty()) return found.toList()

        // Fallback: extract up to two concise 2-3 word content chunks from the sentence.
        val tokens = WORD_TOKEN.findAll(sentence).map { it.value.lowercase() }.toList()
        if (tokens.size < 2) return emptyList()

        var i = 0
        while (i < tokens.size - 1 && found.size < maxPhrases) {
            val w1 = tokens[i]
            val w2 = tokens[i + 1]
            if (w1 !in STOP_WORDS && w2 !in STOP_WORDS) {
                val candidate = if (i + 2 < tokens.size && tokens[i + 2] !in STOP_WORDS && w1.length + w2.length <= 10) {
                    "$w1 $w2 ${tokens[i + 2]}"
                } else {
                    "$w1 $w2"
                }
                normalizePhrase(candidate)?.let { phrase ->
                    if (!phrase.equals(sentence.trim().trimEnd('.', '!', '?'), ignoreCase = true)) {
                        found += phrase
                    }
                }
                i += 2
            } else {
                i++
            }
        }
        return found.take(maxPhrases)
    }

    private fun normalizePhrase(raw: String): String? {
        val cleaned = raw
            .replace(Regex("""["'“”`()\[\]{}•*\-]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('.', '!', '?', ',', ';', ':')
            .trim()
        if (!EarLanguageGuard.isSafeEnglishSpeech(cleaned)) return null
        val words = cleaned.split(' ').filter(String::isNotEmpty)
        if (words.size !in 1..5) return null
        if (words.size == 1 && words[0].length < 4) return null
        return cleaned
    }

    const val MAX_KEY_PHRASES = 3
}

/**
 * Builds the ordered playback segments for a spoken briefing script:
 * - Learning Mode (default): Normal speed x N -> pause -> Slow speed x M -> pause -> Key phrases x K
 * - Quick Briefing Mode: Normal speed x 1
 */
object EarLearningScriptBuilder {

    fun build(
        englishSpeech: String,
        chineseHintSpeech: String?,
        keyPhrases: List<String>,
        config: EarBriefingConfig
    ): SpokenBriefingScript {
        val safePhrases = EarKeyPhraseExtractor.sanitizeAndFill(
            sentence = englishSpeech,
            candidatePhrases = keyPhrases
        )
        if (!config.learningModeEnabled) {
            return SpokenBriefingScript(
                englishSpeech = englishSpeech,
                chineseHintSpeech = chineseHintSpeech,
                keyPhrases = safePhrases,
                segments = listOf(
                    SpeechSegment(
                        text = englishSpeech,
                        speedMultiplier = config.speechRate,
                        pauseAfterMillis = 0L,
                        kind = SpeechSegmentKind.NORMAL
                    )
                ),
                isLearningMode = false
            )
        }

        val normalSpeed = config.speechRate.coerceIn(
            EarBriefingConfig.MIN_SPEECH_RATE,
            EarBriefingConfig.MAX_SPEECH_RATE
        )
        val slowSpeed = config.slowSpeechRate.coerceIn(
            EarBriefingConfig.MIN_SLOW_SPEECH_RATE,
            EarBriefingConfig.MAX_SLOW_SPEECH_RATE
        )
        val pauseMs = config.pauseBetweenPassesMillis.coerceIn(
            EarBriefingConfig.MIN_PAUSE_MILLIS,
            EarBriefingConfig.MAX_PAUSE_MILLIS
        )
        val normalCount = config.normalRepeatCount.coerceIn(0, EarBriefingConfig.MAX_REPEAT_COUNT)
        val slowCount = config.slowRepeatCount.coerceIn(0, EarBriefingConfig.MAX_REPEAT_COUNT)
        val phraseCount = if (config.repeatKeyPhrases && safePhrases.isNotEmpty()) {
            config.keyPhraseRepeatCount.coerceIn(0, EarBriefingConfig.MAX_KEY_PHRASE_REPEAT_COUNT)
        } else {
            0
        }

        val rawSegments = mutableListOf<SpeechSegment>()
        repeat(normalCount) {
            rawSegments += SpeechSegment(
                text = englishSpeech,
                speedMultiplier = normalSpeed,
                pauseAfterMillis = pauseMs,
                kind = SpeechSegmentKind.NORMAL
            )
        }
        repeat(slowCount) {
            rawSegments += SpeechSegment(
                text = englishSpeech,
                speedMultiplier = slowSpeed,
                pauseAfterMillis = pauseMs,
                kind = SpeechSegmentKind.SLOW
            )
        }
        if (phraseCount > 0) {
            val phrasesLine = formatKeyPhrasesSpeech(safePhrases)
            repeat(phraseCount) {
                rawSegments += SpeechSegment(
                    text = phrasesLine,
                    speedMultiplier = slowSpeed,
                    pauseAfterMillis = KEY_PHRASE_REPEAT_GAP_MILLIS,
                    kind = SpeechSegmentKind.KEY_PHRASE
                )
            }
        }

        // Fail open: always guarantee at least one normal-speed pass.
        if (rawSegments.isEmpty()) {
            rawSegments += SpeechSegment(
                text = englishSpeech,
                speedMultiplier = normalSpeed,
                pauseAfterMillis = 0L,
                kind = SpeechSegmentKind.NORMAL
            )
        }

        // Remove trailing pause after the final segment.
        val lastIndex = rawSegments.lastIndex
        rawSegments[lastIndex] = rawSegments[lastIndex].copy(pauseAfterMillis = 0L)

        return SpokenBriefingScript(
            englishSpeech = englishSpeech,
            chineseHintSpeech = chineseHintSpeech,
            keyPhrases = safePhrases,
            segments = rawSegments,
            isLearningMode = true
        )
    }

    internal fun formatKeyPhrasesSpeech(phrases: List<String>): String {
        val joined = phrases.joinToString(". ") { it.trim().trimEnd('.', '!', '?') }
        return if (phrases.size == 1) {
            "Key phrase: $joined."
        } else {
            "Key phrases: $joined."
        }
    }

    private const val KEY_PHRASE_REPEAT_GAP_MILLIS = 450L
}
