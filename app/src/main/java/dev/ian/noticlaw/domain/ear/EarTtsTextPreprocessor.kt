package dev.ian.noticlaw.domain.ear

import kotlin.math.abs

/**
 * Pure-Kotlin English text preprocessor and streaming chunker for lexicon-based
 * neural TTS models (KittenTTS Nano / Kokoro-82M in sherpa-onnx v2.x).
 *
 * Responsibilities:
 * - Expand abbreviations, units, currency symbols, times, ordinals, percentages,
 *   decimals, years, and integers into spoken English words so lexicon G2P never
 *   drops or misreads digits.
 * - Handle emojis cleanly: verbalize a small set of high-signal notification emojis
 *   when standalone or leading, and strip decorative emojis/ZWJ/variation selectors.
 * - Preserve and normalize natural punctuation pauses (comma, period, question,
 *   exclamation) to leverage the model's native prosody.
 * - Split multi-sentence / multi-clause utterances into streaming chunks for low TTFA.
 * - Fail open on empty, redacted, emoji-only, or malformed inputs without throwing.
 */
object EarTtsTextPreprocessor {

    private val CONTROL_AND_ZERO_WIDTH = Regex("""[\u0000-\u001F\u007F\u200B-\u200D\uFE0E\uFE0F\uFEFF]""")
    private val MARKDOWN_DECORATION = Regex("""[*_`~^]+""")
    private val MULTI_SPACE = Regex("""\s+""")

    // High-signal notification emojis mapped when standalone or leading an alert.
    private val SIGNAL_EMOJIS = linkedMapOf(
        "⚠️" to "Warning",
        "⚠" to "Warning",
        "✅" to "Confirmed",
        "❌" to "Failed",
        "👍" to "Thumbs up",
        "👎" to "Thumbs down",
        "❤️" to "Love",
        "❤" to "Love",
        "🔥" to "Urgent",
        "🎉" to "Congratulations",
        "📦" to "Package",
        "🔋" to "Battery",
        "🚗" to "Car",
        "✈️" to "Flight",
        "✈" to "Flight",
        "🌧️" to "Rain",
        "🌧" to "Rain"
    )

    // Strip remaining emoji & pictograph codepoints (BMP symbols + supplementary planes).
    private val EMOJI_STRIP_REGEX = Regex(
        """[\uD83C-\uDBFF\uDC00-\uDFFF]+|[\u2600-\u27BF\u2300-\u23FF\u2B00-\u2BFF]"""
    )

    // Currency patterns (before general number expansion)
    private val USD_PATTERN = Regex("""\$\s*(\d{1,3}(?:,\d{3})*|\d+)(?:\.(\d{1,2}))?""")
    private val YUAN_SYMBOL_PATTERN = Regex("""[¥￥]\s*(\d{1,3}(?:,\d{3})*|\d+)(?:\.(\d{1,2}))?""")
    private val EURO_PATTERN = Regex("""€\s*(\d{1,3}(?:,\d{3})*|\d+)(?:\.(\d{1,2}))?""")
    private val POUND_PATTERN = Regex("""£\s*(\d{1,3}(?:,\d{3})*|\d+)(?:\.(\d{1,2}))?""")
    private val CURRENCY_CODE_AMOUNT_PATTERN = Regex(
        """\b(RMB|CNY|USD|EUR|GBP)\s*(\d{1,3}(?:,\d{3})*|\d+)(?:\.(\d{1,2}))?\b""",
        RegexOption.IGNORE_CASE
    )

    // Time patterns: 7:30 PM, 14:05, 7:00am
    private val TIME_PATTERN = Regex("""\b(\d{1,2}):(\d{2})(?:\s*(a\.?m\.?|p\.?m\.?))?\b""", RegexOption.IGNORE_CASE)
    private val HOUR_MERIDIEM_PATTERN = Regex("""\b(\d{1,2})\s*(a\.?m\.?|p\.?m\.?)\b""", RegexOption.IGNORE_CASE)

    // Version numbers: v2.0.4, v1.0
    private val VERSION_PATTERN = Regex("""\bv(\d+(?:\.\d+)+)\b""", RegexOption.IGNORE_CASE)

    // Ratio / schedule: 24/7
    private val SCHEDULE_24_7_PATTERN = Regex("""\b24/7\b""")

    // Percentages: 85%, 12.5%
    private val PERCENT_PATTERN = Regex("""(-?\d+(?:\.\d+)?)\s*%""")

    // Temperature units: 26°C, 72°F
    private val TEMP_PATTERN = Regex("""(-?\d+(?:\.\d+)?)\s*°\s*([CF])\b""", RegexOption.IGNORE_CASE)

    // Number + unit abbreviations
    private val NUMBER_UNIT_PATTERN = Regex(
        """\b(\d+(?:\.\d+)?)\s*(km|kg|mg|ml|gb|mb|kb|tb|ms|hrs?|mins?|secs?)\b""",
        RegexOption.IGNORE_CASE
    )

    // Ordinals: 1st, 2nd, 3rd, 21st
    private val ORDINAL_PATTERN = Regex("""\b(\d+)(st|nd|rd|th)\b""", RegexOption.IGNORE_CASE)

    // Context-aware years (in/since/until/by/year 1900-2099)
    private val CONTEXT_YEAR_PATTERN = Regex(
        """\b(in|since|until|by|before|after|from|year)\s+(19\d{2}|20\d{2})\b""",
        RegexOption.IGNORE_CASE
    )

    // Decimals: 3.14, 25.50
    private val DECIMAL_PATTERN = Regex("""(?<![A-Za-z0-9])(-?)(\d+)\.(\d+)(?![A-Za-z0-9.])""")

    // Plain or comma-separated integers: -5, 1,250, 42
    private val INTEGER_PATTERN = Regex("""(?<![A-Za-z0-9])(-?)(\d{1,3}(?:,\d{3})+|\d+)(?![A-Za-z0-9])""")

    // Hash number: #4 -> number 4
    private val HASH_NUMBER_PATTERN = Regex("""#(\d+)""")

    // Abbreviation replacement rules (applied with word boundaries)
    private val TITLE_ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        Regex("""\bDr\.""") to "Doctor",
        Regex("""\bMr\.""") to "Mister",
        Regex("""\bMrs\.""") to "Missus",
        Regex("""\bMs\.""") to "Miss",
        Regex("""\bProf\.""") to "Professor",
        Regex("""\bSt\.\s+(?=[A-Z])""") to "Saint ",
        Regex("""\bAve\.""") to "Avenue",
        Regex("""\bBlvd\.""") to "Boulevard",
        Regex("""\bRd\.""") to "Road"
    )

    private val GENERAL_ABBREVIATIONS: List<Pair<Regex, String>> = listOf(
        Regex("""\be\.g\.?,?""", RegexOption.IGNORE_CASE) to "for example,",
        Regex("""\bi\.e\.?,?""", RegexOption.IGNORE_CASE) to "that is,",
        Regex("""\betc\.""", RegexOption.IGNORE_CASE) to "et cetera",
        Regex("""\bvs\.?\b""", RegexOption.IGNORE_CASE) to "versus",
        Regex("""\bapprox\.""", RegexOption.IGNORE_CASE) to "approximately",
        Regex("""\bw/\b""", RegexOption.IGNORE_CASE) to "with",
        Regex("""\bw/o\b""", RegexOption.IGNORE_CASE) to "without",
        Regex("""\bASAP\b""") to "as soon as possible",
        Regex("""\bFYI\b""") to "for your information",
        Regex("""\bTBD\b""") to "to be determined",
        Regex("""\bWIP\b""") to "work in progress",
        Regex("""\bETA\b""") to "E T A",
        Regex("""\bOTP\b""") to "O T P",
        Regex("""\bSMS\b""") to "S M S",
        Regex("""\bATM\b""") to "A T M",
        Regex("""\bCEO\b""") to "C E O",
        Regex("""\bFAQ\b""") to "F A Q",
        Regex("""\bAPI\b""") to "A P I",
        Regex("""\bURL\b""") to "U R L",
        Regex("""\bHR\b""") to "H R",
        Regex("""\bPR\b""") to "P R",
        Regex("""\bWi-?Fi\b""", RegexOption.IGNORE_CASE) to "Wi Fi",
        Regex("""\bRMB\b""", RegexOption.IGNORE_CASE) to "yuan",
        Regex("""\bCNY\b""", RegexOption.IGNORE_CASE) to "yuan",
        Regex("""\bUSD\b""") to "U S dollars",
        Regex("""\bEUR\b""") to "euros",
        Regex("""\bGBP\b""") to "pounds"
    )

    // Spoken brand/app phonetic splits using words present in lexicon-en-us.txt
    // so lexicon-based G2P in sherpa-onnx v2.x never silently drops common app names as OOV.
    private val BRAND_PRONUNCIATIONS: List<Pair<Regex, String>> = listOf(
        Regex("""\bNotiClaw\b""", RegexOption.IGNORE_CASE) to "Note E Claw",
        Regex("""\bWeChat\b""", RegexOption.IGNORE_CASE) to "We Chat",
        Regex("""\bAlipay\b""", RegexOption.IGNORE_CASE) to "Al lee Pay",
        Regex("""\bMeituan\b""", RegexOption.IGNORE_CASE) to "May too wan",
        Regex("""\bTaobao\b""", RegexOption.IGNORE_CASE) to "Tao Bao",
        Regex("""\bTmall\b""", RegexOption.IGNORE_CASE) to "T Mall",
        Regex("""\bDingTalk\b""", RegexOption.IGNORE_CASE) to "Ding Talk",
        Regex("""\bFeishu\b""", RegexOption.IGNORE_CASE) to "Fay Shoe",
        Regex("""\bWeCom\b""", RegexOption.IGNORE_CASE) to "We Com",
        Regex("""\bDouyin\b""", RegexOption.IGNORE_CASE) to "Dough Yin",
        Regex("""\bBilibili\b""", RegexOption.IGNORE_CASE) to "Billy Billy",
        Regex("""\bPinduoduo\b""", RegexOption.IGNORE_CASE) to "Pin Duo Duo",
        Regex("""\bEleme\b""", RegexOption.IGNORE_CASE) to "El la May",
        Regex("""\bAmap\b""", RegexOption.IGNORE_CASE) to "A Map",
        Regex("""\bQingju\b""", RegexOption.IGNORE_CASE) to "Ching Joo",
        Regex("""\biQIYI\b""", RegexOption.IGNORE_CASE) to "I Chee Yee",
        Regex("""\bYouku\b""", RegexOption.IGNORE_CASE) to "You Koo",
        Regex("""\bNetEase\b""", RegexOption.IGNORE_CASE) to "Net Ease",
        Regex("""\bTenpay\b""", RegexOption.IGNORE_CASE) to "Ten Pay",
        Regex("""\bJD\b""") to "J D",
        Regex("""\bQQ\b""") to "Q Q"
    )

    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
        "seventeen", "eighteen", "nineteen"
    )

    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
    )

    private val ORDINAL_ONES = mapOf(
        1 to "first", 2 to "second", 3 to "third", 4 to "fourth", 5 to "fifth",
        6 to "sixth", 7 to "seventh", 8 to "eighth", 9 to "ninth", 10 to "tenth",
        11 to "eleventh", 12 to "twelfth", 13 to "thirteenth", 14 to "fourteenth",
        15 to "fifteenth", 16 to "sixteenth", 17 to "seventeenth", 18 to "eighteenth",
        19 to "nineteenth"
    )

    private val ORDINAL_TENS = mapOf(
        20 to "twentieth", 30 to "thirtieth", 40 to "fortieth", 50 to "fiftieth",
        60 to "sixtieth", 70 to "seventieth", 80 to "eightieth", 90 to "ninetieth"
    )

    /**
     * Normalizes an English notification briefing string into natural spoken text
     * tailored for neural TTS prosody and lexicon-based G2P.
     */
    fun preprocess(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        return runCatching {
            var text = rawText.trim()
            if (text.isEmpty()) return ""

            // 1. Handle emojis before stripping control/variation selectors.
            text = handleEmojis(text)

            // 2. Strip markdown wrappers, control characters, and any stray CJK characters
            // so the English TTS channel can never synthesize Chinese text.
            text = EarLanguageGuard.stripCjkChars(
                text
                    .replace(CONTROL_AND_ZERO_WIDTH, "")
                    .replace(MARKDOWN_DECORATION, "")
            )
            if (text.isEmpty()) return ""

            // 3. Normalize common symbols before numeric & abbreviation passes.
            text = text
                .replace("&", " and ")
                .replace(HASH_NUMBER_PATTERN, "number $1")
                .replace(Regex("""(?<=\S)\s*/\s*(?=\S)""")) { match ->
                    if (text.contains("24/7")) match.value else " or "
                }
            text = text.replace(SCHEDULE_24_7_PATTERN, "twenty-four seven")
            text = text.replace(Regex("""(?<=\w)/(?=\w)"""), " or ")
            text = text.replace(Regex("""(?<=\s)@(?=\s)"""), "at")
            text = text.replace(Regex("""(?<=\s)@([A-Za-z])"""), " at $1")

            // 4. Expand abbreviations (titles, common tokens, and OOV-safe brand pronunciations).
            for ((regex, replacement) in TITLE_ABBREVIATIONS) {
                text = regex.replace(text, replacement)
            }
            for ((regex, replacement) in GENERAL_ABBREVIATIONS) {
                text = regex.replace(text, replacement)
            }
            for ((regex, replacement) in BRAND_PRONUNCIATIONS) {
                text = regex.replace(text, replacement)
            }

            // 5. Expand structured numeric forms (currency, time, versions, temp, percent, units, ordinals, years).
            text = expandCurrencies(text)
            text = expandTimes(text)
            text = expandVersions(text)
            text = expandTemperatures(text)
            text = expandPercentages(text)
            text = expandNumberUnits(text)
            text = expandOrdinals(text)
            text = expandContextYears(text)
            text = expandDecimals(text)
            text = expandIntegers(text)

            // 6. Normalize punctuation for crisp neural TTS prosody pauses.
            text = normalizePunctuationForProsody(text)
            text
        }.getOrElse {
            // Fail open: return sanitized ASCII-safe fallback text rather than throwing.
            rawText.replace(CONTROL_AND_ZERO_WIDTH, "").replace(MULTI_SPACE, " ").trim()
        }
    }

    /**
     * Splits preprocessed text into natural sentence/clause chunks so sherpa-onnx can
     * stream PCM buffers to AudioTrack with minimal time-to-first-audio (TTFA).
     */
    fun splitIntoStreamingChunks(
        preprocessedText: String,
        maxWordsPerChunk: Int = DEFAULT_MAX_WORDS_PER_CHUNK
    ): List<String> {
        val cleaned = preprocessedText.trim()
        if (cleaned.isEmpty()) return emptyList()
        val limit = maxWordsPerChunk.coerceAtLeast(4)

        // First split on terminal sentence boundaries while keeping the terminator attached.
        val sentenceMatches = Regex("""[^.!?]+[.!?]?""").findAll(cleaned)
            .map { it.value.trim() }
            .filter(String::isNotEmpty)
            .toList()

        val rawSentences = if (sentenceMatches.isEmpty()) listOf(cleaned) else sentenceMatches
        val chunks = mutableListOf<String>()

        for (sentence in rawSentences) {
            val words = sentence.split(MULTI_SPACE).filter(String::isNotEmpty)
            if (words.size <= limit) {
                chunks += ensureChunkPunctuation(sentence)
                continue
            }

            // Split longer sentences at clause pauses (comma/semicolon/colon) when possible.
            val clauses = Regex("""[^,;:]+[,;:]?""").findAll(sentence)
                .map { it.value.trim() }
                .filter(String::isNotEmpty)
                .toList()

            val buffer = StringBuilder()
            var bufferWordCount = 0
            for (clause in clauses) {
                val clauseWords = clause.split(MULTI_SPACE).filter(String::isNotEmpty)
                if (clauseWords.size > limit) {
                    if (buffer.isNotEmpty()) {
                        chunks += ensureChunkPunctuation(buffer.toString())
                        buffer.clear()
                        bufferWordCount = 0
                    }
                    var idx = 0
                    while (idx < clauseWords.size) {
                        val end = minOf(idx + limit, clauseWords.size)
                        val slice = clauseWords.subList(idx, end).joinToString(" ")
                        chunks += ensureChunkPunctuation(slice)
                        idx = end
                    }
                } else if (bufferWordCount > 0 && bufferWordCount + clauseWords.size > limit) {
                    chunks += ensureChunkPunctuation(buffer.toString())
                    buffer.clear()
                    buffer.append(clause)
                    bufferWordCount = clauseWords.size
                } else {
                    if (buffer.isNotEmpty()) buffer.append(' ')
                    buffer.append(clause)
                    bufferWordCount += clauseWords.size
                }
            }
            if (buffer.isNotEmpty()) {
                chunks += ensureChunkPunctuation(buffer.toString())
            }
        }

        // Merge tiny trailing fragments (< 3 words) into the previous chunk to avoid choppy prosody.
        if (chunks.size <= 1) return chunks
        val merged = mutableListOf<String>()
        for (chunk in chunks) {
            val wordCount = chunk.split(MULTI_SPACE).count(String::isNotEmpty)
            if (merged.isNotEmpty() && wordCount <= 2) {
                val prev = merged.removeAt(merged.lastIndex)
                merged += "$prev $chunk"
            } else {
                merged += chunk
            }
        }
        return merged
    }

    private fun handleEmojis(input: String): String {
        val trimmed = input.trim()
        // Check if input starts with a high-signal emoji (e.g. "⚠️ Payment failed" or standalone "👍").
        var working = trimmed
        val leadingSignal = SIGNAL_EMOJIS.entries.firstOrNull { (emoji, _) ->
            working.startsWith(emoji)
        }
        if (leadingSignal != null) {
            val rest = working.removePrefix(leadingSignal.key).trim()
            val restWithoutEmojis = EMOJI_STRIP_REGEX.replace(rest, "")
                .replace(CONTROL_AND_ZERO_WIDTH, "")
                .trim()
            working = if (restWithoutEmojis.isEmpty()) {
                "${leadingSignal.value}."
            } else {
                "${leadingSignal.value}, $rest"
            }
        }

        // Strip all remaining decorative emojis so G2P never sees raw pictographs.
        val stripped = EMOJI_STRIP_REGEX.replace(working, " ").trim()
        if (stripped.isNotEmpty()) return stripped

        // Fallback for emoji-only messages containing a known signal emoji anywhere.
        val anySignal = SIGNAL_EMOJIS.entries.firstOrNull { (emoji, _) -> input.contains(emoji) }
        return anySignal?.let { "${it.value}." }.orEmpty()
    }

    private fun expandCurrencies(input: String): String {
        var text = input
        text = USD_PATTERN.replace(text) { m ->
            formatCurrency(m.groupValues[1], m.groupValues[2], "dollar", "dollars", "cent", "cents")
        }
        text = YUAN_SYMBOL_PATTERN.replace(text) { m ->
            formatYuan(m.groupValues[1], m.groupValues[2])
        }
        text = EURO_PATTERN.replace(text) { m ->
            formatCurrency(m.groupValues[1], m.groupValues[2], "euro", "euros", "cent", "cents")
        }
        text = POUND_PATTERN.replace(text) { m ->
            formatCurrency(m.groupValues[1], m.groupValues[2], "pound", "pounds", "penny", "pence")
        }
        text = CURRENCY_CODE_AMOUNT_PATTERN.replace(text) { m ->
            val code = m.groupValues[1].uppercase()
            val whole = m.groupValues[2]
            val frac = m.groupValues[3]
            when (code) {
                "RMB", "CNY" -> formatYuan(whole, frac)
                "USD" -> formatCurrency(whole, frac, "dollar", "dollars", "cent", "cents")
                "EUR" -> formatCurrency(whole, frac, "euro", "euros", "cent", "cents")
                "GBP" -> formatCurrency(whole, frac, "pound", "pounds", "penny", "pence")
                else -> m.value
            }
        }
        return text
    }

    private fun formatYuan(wholeRaw: String, fracRaw: String): String {
        val whole = wholeRaw.replace(",", "").toLongOrNull() ?: return wholeRaw
        val trimmedFrac = fracRaw.trimEnd('0')
        return if (trimmedFrac.isEmpty()) {
            "${numberToWords(whole)} yuan"
        } else {
            val digits = trimmedFrac.map { digitToWord(it) }.joinToString(" ")
            "${numberToWords(whole)} point $digits yuan"
        }
    }

    private fun formatCurrency(
        wholeRaw: String,
        fracRaw: String,
        singularMajor: String,
        pluralMajor: String,
        singularMinor: String,
        pluralMinor: String
    ): String {
        val whole = wholeRaw.replace(",", "").toLongOrNull() ?: return wholeRaw
        val majorLabel = if (whole == 1L) singularMajor else pluralMajor
        if (fracRaw.isEmpty()) {
            return "${numberToWords(whole)} $majorLabel"
        }
        val cents = fracRaw.padEnd(2, '0').take(2).toLongOrNull() ?: 0L
        if (cents == 0L) {
            return "${numberToWords(whole)} $majorLabel"
        }
        val minorLabel = if (cents == 1L) singularMinor else pluralMinor
        return if (whole == 0L) {
            "${numberToWords(cents)} $minorLabel"
        } else {
            "${numberToWords(whole)} $majorLabel and ${numberToWords(cents)} $minorLabel"
        }
    }

    private fun expandTimes(input: String): String {
        var text = TIME_PATTERN.replace(input) { m ->
            val hour = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val minute = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            if (hour > 24 || minute > 59) return@replace m.value
            val meridiem = formatMeridiem(m.groupValues[3])
            val hourWords = numberToWords(hour.toLong())
            val minutePart = when {
                minute == 0 && meridiem.isNotEmpty() -> ""
                minute == 0 -> " o'clock"
                minute < 10 -> " oh ${numberToWords(minute.toLong())}"
                else -> " ${numberToWords(minute.toLong())}"
            }
            val meridiemPart = if (meridiem.isNotEmpty()) " $meridiem" else ""
            "$hourWords$minutePart$meridiemPart"
        }
        text = HOUR_MERIDIEM_PATTERN.replace(text) { m ->
            val hour = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            if (hour !in 1..12) return@replace m.value
            "${numberToWords(hour.toLong())} ${formatMeridiem(m.groupValues[2])}"
        }
        return text
    }

    private fun formatMeridiem(raw: String): String {
        if (raw.isBlank()) return ""
        val clean = raw.lowercase().replace(".", "")
        return when (clean) {
            "am" -> "A M"
            "pm" -> "P M"
            else -> ""
        }
    }

    private fun expandVersions(input: String): String =
        VERSION_PATTERN.replace(input) { m ->
            val parts = m.groupValues[1].split(".")
                .map { seg -> seg.toLongOrNull()?.let(::numberToWords) ?: seg }
            "version ${parts.joinToString(" point ")}"
        }

    private fun expandTemperatures(input: String): String =
        TEMP_PATTERN.replace(input) { m ->
            val rawNum = m.groupValues[1]
            val unit = if (m.groupValues[2].equals("C", ignoreCase = true)) {
                "degrees Celsius"
            } else {
                "degrees Fahrenheit"
            }
            "${expandNumericToken(rawNum)} $unit"
        }

    private fun expandPercentages(input: String): String =
        PERCENT_PATTERN.replace(input) { m ->
            "${expandNumericToken(m.groupValues[1])} percent"
        }

    private fun expandNumberUnits(input: String): String =
        NUMBER_UNIT_PATTERN.replace(input) { m ->
            val rawNum = m.groupValues[1]
            val numericVal = rawNum.toDoubleOrNull()
            val singular = numericVal != null && abs(numericVal - 1.0) < 1e-6
            val unit = when (m.groupValues[2].lowercase()) {
                "km" -> if (singular) "kilometer" else "kilometers"
                "kg" -> if (singular) "kilogram" else "kilograms"
                "mg" -> if (singular) "milligram" else "milligrams"
                "ml" -> if (singular) "milliliter" else "milliliters"
                "gb" -> if (singular) "gigabyte" else "gigabytes"
                "mb" -> if (singular) "megabyte" else "megabytes"
                "kb" -> if (singular) "kilobyte" else "kilobytes"
                "tb" -> if (singular) "terabyte" else "terabytes"
                "ms" -> if (singular) "millisecond" else "milliseconds"
                "hr", "hrs" -> if (singular) "hour" else "hours"
                "min", "mins" -> if (singular) "minute" else "minutes"
                "sec", "secs" -> if (singular) "second" else "seconds"
                else -> m.groupValues[2]
            }
            "${expandNumericToken(rawNum)} $unit"
        }

    private fun expandOrdinals(input: String): String =
        ORDINAL_PATTERN.replace(input) { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return@replace m.value
            ordinalToWords(value)
        }

    private fun expandContextYears(input: String): String =
        CONTEXT_YEAR_PATTERN.replace(input) { m ->
            val prep = m.groupValues[1]
            val year = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            "$prep ${yearToWords(year)}"
        }

    private fun expandDecimals(input: String): String =
        DECIMAL_PATTERN.replace(input) { m ->
            val sign = if (m.groupValues[1] == "-") "minus " else ""
            val whole = m.groupValues[2].toLongOrNull() ?: return@replace m.value
            val fracRaw = m.groupValues[3]
            val trimmedFrac = if (fracRaw.length == 2 && fracRaw.endsWith('0')) {
                fracRaw.dropLast(1)
            } else {
                fracRaw
            }
            val fracWords = trimmedFrac.map(::digitToWord).joinToString(" ")
            "$sign${numberToWords(whole)} point $fracWords"
        }

    private fun expandIntegers(input: String): String =
        INTEGER_PATTERN.replace(input) { m ->
            val sign = if (m.groupValues[1] == "-") "minus " else ""
            val clean = m.groupValues[2].replace(",", "")
            if (clean.length > 9) {
                // Speak very long digit strings digit-by-digit rather than overflowing.
                return@replace sign + clean.map(::digitToWord).joinToString(" ")
            }
            val value = clean.toLongOrNull() ?: return@replace m.value
            "$sign${numberToWords(value)}"
        }

    private fun expandNumericToken(token: String): String {
        val negative = token.startsWith("-")
        val body = token.removePrefix("-")
        val prefix = if (negative) "minus " else ""
        return if ('.' in body) {
            val parts = body.split('.', limit = 2)
            val whole = parts[0].toLongOrNull() ?: return token
            val frac = parts[1].map(::digitToWord).joinToString(" ")
            "$prefix${numberToWords(whole)} point $frac"
        } else {
            val whole = body.toLongOrNull() ?: return token
            "$prefix${numberToWords(whole)}"
        }
    }

    private fun normalizePunctuationForProsody(input: String): String {
        var text = input
            // Replace brackets/pipes/dashes with natural comma pauses.
            .replace(Regex("""\s*[—–]\s*"""), ", ")
            .replace(Regex("""\s+-\s+"""), ", ")
            .replace(Regex("""\s*\|\s*"""), ", ")
            .replace(Regex("""[()\[\]{}]"""), " ")
            // Convert colons and semicolons to comma pauses so neural TTS adds a clean breath.
            .replace(Regex("""\s*[:;]\s*"""), ", ")
            // Normalize ellipses to a brief pause.
            .replace(Regex("""\.{2,}|…+"""), ", ")
            // Collapse repeated exclamations / questions / commas.
            .replace(Regex("""!{2,}"""), "!")
            .replace(Regex("""\?{2,}"""), "?")
            .replace(Regex(""",\s*,+"""), ", ")
            // Clean space before punctuation and ensure space after punctuation.
            .replace(Regex("""\s+([,.!?])"""), "$1")
            .replace(Regex("""([,.!?])(?=[A-Za-z])"""), "$1 ")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trimStart(',', '.', '!', '?')
            .trim()

        if (text.isEmpty()) return ""
        if (text.last() !in setOf('.', '!', '?')) {
            text = text.trimEnd(',', ';', ':') + "."
        }
        return text
    }

    private fun ensureChunkPunctuation(chunk: String): String {
        val trimmed = chunk.trim()
        if (trimmed.isEmpty()) return trimmed
        return if (trimmed.last() in setOf('.', '!', '?', ',')) trimmed else "$trimmed."
    }

    internal fun numberToWords(n: Long): String {
        if (n < 0) return "minus ${numberToWords(-n)}"
        if (n < 20) return ONES[n.toInt()]
        if (n < 100) {
            val ten = TENS[(n / 10).toInt()]
            val rem = (n % 10).toInt()
            return if (rem == 0) ten else "$ten-${ONES[rem]}"
        }
        if (n < 1_000) {
            val hundred = "${ONES[(n / 100).toInt()]} hundred"
            val rem = n % 100
            return if (rem == 0L) hundred else "$hundred ${numberToWords(rem)}"
        }
        if (n < 1_000_000) {
            val thousand = "${numberToWords(n / 1_000)} thousand"
            val rem = n % 1_000
            return if (rem == 0L) thousand else "$thousand ${numberToWords(rem)}"
        }
        if (n < 1_000_000_000) {
            val million = "${numberToWords(n / 1_000_000)} million"
            val rem = n % 1_000_000
            return if (rem == 0L) million else "$million ${numberToWords(rem)}"
        }
        return n.toString().map(::digitToWord).joinToString(" ")
    }

    internal fun ordinalToWords(n: Long): String {
        if (n <= 0) return numberToWords(n)
        if (n <= 19) return ORDINAL_ONES[n.toInt()] ?: numberToWords(n)
        if (n < 100) {
            val tensPart = ((n / 10) * 10).toInt()
            val onesPart = (n % 10).toInt()
            return if (onesPart == 0) {
                ORDINAL_TENS[tensPart] ?: numberToWords(n)
            } else {
                "${TENS[tensPart / 10]}-${ORDINAL_ONES[onesPart]}"
            }
        }
        val words = numberToWords(n)
        val lastSpace = words.lastIndexOf(' ')
        if (lastSpace < 0) return "${words}th"
        val prefix = words.substring(0, lastSpace)
        val lastNum = n % 100
        return if (lastNum == 0L) {
            "${words}th"
        } else {
            "$prefix ${ordinalToWords(lastNum)}"
        }
    }

    internal fun yearToWords(year: Int): String {
        if (year in 2000..2009) {
            return numberToWords(year.toLong())
        }
        val hi = year / 100
        val lo = year % 100
        return when {
            lo == 0 -> "${numberToWords(hi.toLong())} hundred"
            lo < 10 -> "${numberToWords(hi.toLong())} oh ${numberToWords(lo.toLong())}"
            else -> "${numberToWords(hi.toLong())} ${numberToWords(lo.toLong())}"
        }
    }

    private fun digitToWord(c: Char): String = when (c) {
        '0' -> "zero"
        '1' -> "one"
        '2' -> "two"
        '3' -> "three"
        '4' -> "four"
        '5' -> "five"
        '6' -> "six"
        '7' -> "seven"
        '8' -> "eight"
        '9' -> "nine"
        else -> c.toString()
    }

    const val DEFAULT_MAX_WORDS_PER_CHUNK = 14
}
