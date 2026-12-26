package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.message.MessageRedactor
import dev.ian.noticlaw.domain.message.RedactionOptions

/**
 * Strips PII, URLs, long numeric identifiers, and emoji from text before translation or TTS.
 */
object EarPiiSanitizer {
    private val URL_PATTERN = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_PATTERN = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val CHINA_ID_PATTERN = Regex("""(?<!\d)\d{17}[\dXx](?!\d)""")
    private val LONG_DIGITS_PATTERN = Regex("""(?<!\d)\d{10,20}(?!\d)""")
    private val MASKED_PHONE_PATTERN = Regex("""(?:\+?86[-\s]?)?1[3-9]\d\*{4}\d{4}""")
    private val MULTI_SPACE_PATTERN = Regex("""[ \t\u00A0\r\n]+""")

    fun sanitizeForTranslation(input: String, maskAmounts: Boolean = false): String {
        var text = MessageRedactor.redact(
            input,
            RedactionOptions(
                maskPhoneNumbers = true,
                maskVerificationCodes = true,
                maskAmounts = maskAmounts
            )
        )
        text = URL_PATTERN.replace(text, "")
        text = EMAIL_PATTERN.replace(text, "")
        text = CHINA_ID_PATTERN.replace(text, "")
        text = MASKED_PHONE_PATTERN.replace(text, "")
        text = LONG_DIGITS_PATTERN.replace(text, "")
        text = stripEmojisAndControls(text)
        return MULTI_SPACE_PATTERN.replace(text, " ")
            .trim()
            .trimStart(',', '，', ':', '：', ';', '；', '-', '—', '·')
            .trim()
    }

    fun sanitizeSender(sender: String?): String? {
        val raw = sender?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val redacted = MessageRedactor.redactSender(
            raw,
            RedactionOptions(
                maskPhoneNumbers = true,
                maskVerificationCodes = false,
                maskAmounts = false
            )
        ).orEmpty()
        if (MASKED_PHONE_PATTERN.containsMatchIn(redacted) || LONG_DIGITS_PATTERN.containsMatchIn(redacted)) {
            return null
        }
        val cleaned = MULTI_SPACE_PATTERN.replace(stripEmojisAndControls(redacted), " ").trim()
        return cleaned.takeIf { it.isNotEmpty() && it.length <= MAX_SENDER_CHARS }
    }

    private fun stripEmojisAndControls(input: String): String {
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isEmojiOrInvisible =
                cp in 0x1F000..0x1FAFF ||
                    cp in 0x2600..0x27BF ||
                    cp == 0xFE0F ||
                    cp == 0x200D ||
                    cp == 0x200B ||
                    cp == 0xFEFF
            if (!isEmojiOrInvisible && !Character.isISOControl(cp)) {
                out.appendCodePoint(cp)
            }
            i += charCount
        }
        return out.toString()
    }

    private const val MAX_SENDER_CHARS = 24
}
