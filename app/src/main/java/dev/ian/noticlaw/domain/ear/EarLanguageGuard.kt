package dev.ian.noticlaw.domain.ear

/**
 * Strict language safety guardrail ensuring that English-only Ear Briefing playback
 * never speaks Chinese characters (ideographs, Bopomofo, CJK punctuation, or fullwidth CJK forms)
 * across any translation, cache, fallback, or TTS path.
 */
object EarLanguageGuard {

    private val MULTI_SPACE = Regex("""\s+""")

    /**
     * Returns true if [text] contains any CJK ideograph, radical, Bopomofo symbol,
     * CJK symbol/punctuation, or fullwidth CJK punctuation/form.
     */
    fun containsCjk(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (isCjkCodePoint(cp)) return true
            index += Character.charCount(cp)
        }
        return false
    }

    /**
     * Returns true only when [text] is non-blank, contains zero CJK code points,
     * and contains at least two ASCII Latin letters suitable for English TTS.
     */
    fun isSafeEnglishSpeech(text: String?): Boolean {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (containsCjk(trimmed)) return false
        val latinCount = trimmed.count { it in 'A'..'Z' || it in 'a'..'z' }
        return latinCount >= 2
    }

    /**
     * Strips any CJK code points from [text] as a last-line defense in the English TTS preprocessor.
     */
    fun stripCjkChars(text: String): String {
        if (!containsCjk(text)) return text
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (!isCjkCodePoint(cp)) {
                out.appendCodePoint(cp)
            } else {
                out.append(' ')
            }
            index += Character.charCount(cp)
        }
        return MULTI_SPACE.replace(out.toString(), " ").trim()
    }

    /**
     * Final fail-closed playback gate applied before handing a script to any TTS engine:
     * - Rejects any script whose [SpokenBriefingScript.englishSpeech] or any [SpeechSegment.text]
     *   is not strictly safe English (zero CJK).
     * - Filters [SpokenBriefingScript.keyPhrases] to strictly safe English.
     * - In [EarPlaybackMode.ENGLISH_ONLY], unconditionally strips [SpokenBriefingScript.chineseHintSpeech].
     */
    fun enforcePlaybackMode(
        script: SpokenBriefingScript,
        mode: EarPlaybackMode
    ): SpokenBriefingScript? {
        if (!isSafeEnglishSpeech(script.englishSpeech)) {
            return null
        }
        if (script.segments.any { !isSafeEnglishSpeech(it.text) }) {
            return null
        }
        val safePhrases = script.keyPhrases.filter(::isSafeEnglishSpeech)
        return when (mode) {
            EarPlaybackMode.ENGLISH_ONLY -> script.copy(
                chineseHintSpeech = null,
                keyPhrases = safePhrases
            )
            EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH -> script.copy(
                keyPhrases = safePhrases
            )
        }
    }

    private fun isCjkCodePoint(cp: Int): Boolean {
        return cp in 0x2E80..0x2EFF || // CJK Radicals Supplement
            cp in 0x2F00..0x2FDF || // Kangxi Radicals
            cp in 0x3000..0x303F || // CJK Symbols and Punctuation
            cp in 0x3100..0x312F || // Bopomofo
            cp in 0x31A0..0x31BF || // Bopomofo Extended
            cp in 0x31C0..0x31EF || // CJK Strokes
            cp in 0x3400..0x4DBF || // CJK Unified Ideographs Extension A
            cp in 0x4E00..0x9FFF || // CJK Unified Ideographs
            cp in 0xF900..0xFAFF || // CJK Compatibility Ideographs
            cp in 0xFE30..0xFE4F || // CJK Compatibility Forms
            cp in 0xFF00..0xFFEF || // Halfwidth and Fullwidth Forms (e.g. ，。！？（）【】)
            cp in 0x20000..0x2FA1F // CJK Unified Ideographs Extensions B–G + Compatibility Supplement
    }
}
