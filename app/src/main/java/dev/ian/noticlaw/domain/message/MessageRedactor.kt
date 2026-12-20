package dev.ian.noticlaw.domain.message

data class RedactionOptions(
    val maskPhoneNumbers: Boolean = true,
    val maskVerificationCodes: Boolean = true,
    val maskAmounts: Boolean = true
) {
    val any: Boolean get() = maskPhoneNumbers || maskVerificationCodes || maskAmounts
}

/** Masks personal data in exported text. Each category can be switched off. */
object MessageRedactor {
    private val CODE_NEAR_KEYWORD = Regex(
        "(验证码|校验码|动态码|动态密码|确认码|安全码|code|otp|passcode)([^0-9A-Za-z]{0,12})([0-9]{4,8})",
        RegexOption.IGNORE_CASE
    )
    private val CODE_BEFORE_KEYWORD = Regex(
        "(?<![0-9])([0-9]{4,8})([^0-9]{0,6})(为您的|是您的|is your)",
        RegexOption.IGNORE_CASE
    )

    fun redact(text: String, options: RedactionOptions): String {
        var result = text
        if (options.maskVerificationCodes) {
            result = CODE_NEAR_KEYWORD.replace(result) { m ->
                m.groupValues[1] + m.groupValues[2] + "*".repeat(m.groupValues[3].length)
            }
            result = CODE_BEFORE_KEYWORD.replace(result) { m ->
                "*".repeat(m.groupValues[1].length) + m.groupValues[2] + m.groupValues[3]
            }
        }
        if (options.maskPhoneNumbers) {
            result = MessagePatterns.CHINA_MOBILE.replace(result) { m -> maskPhone(m.value) }
        }
        if (options.maskAmounts) {
            result = MessagePatterns.AMOUNT.replace(result) { m ->
                val currency = m.groups[1]?.value
                if (currency != null) "$currency**.**" else "**.**元"
            }
        }
        return result
    }

    /** Keeps the first 3 and last 4 digits, the usual masked format in China. */
    fun maskPhone(value: String): String {
        val digits = value.filter(Char::isDigit)
        val local = digits.takeLast(11)
        if (local.length < 11) return "*".repeat(value.length)
        val prefix = value.substring(0, value.length - countTrailingLocal(value))
        return prefix + local.take(3) + "****" + local.takeLast(4)
    }

    private fun countTrailingLocal(value: String): Int {
        var digits = 0
        var index = value.length
        while (index > 0 && digits < 11) {
            index--
            if (value[index].isDigit()) digits++
        }
        return value.length - index
    }

    /** Masks a sender that is a phone number; service numbers like 10086 stay readable. */
    fun redactSender(sender: String?, options: RedactionOptions): String? {
        if (sender == null || !options.maskPhoneNumbers) return sender
        return if (MessagePatterns.CHINA_MOBILE.matches(sender.trim())) maskPhone(sender.trim()) else sender
    }
}
