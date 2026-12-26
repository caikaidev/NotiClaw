package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind

data class SpokenBriefingScript(
    val englishSpeech: String,
    val chineseHintSpeech: String? = null
)

/**
 * Deterministic L0 formatter for English passthrough, charge alerts, burst summaries,
 * and final spoken script assembly. Never invokes an LLM for monetary amounts.
 */
object EarTemplateFormatter {

    private val LATIN_WORD_PATTERN = Regex("""[A-Za-z]+(?:'[A-Za-z]+)?""")
    private val KNOWN_MERCHANTS_EN = mapOf(
        "美团单车" to "Meituan Bike",
        "美团" to "Meituan",
        "哈啰单车" to "Hello Bike",
        "哈啰出行" to "Hello Travel",
        "哈啰" to "Hello Bike",
        "青桔单车" to "Qingju Bike",
        "青桔" to "Qingju",
        "滴滴" to "Didi",
        "支付宝" to "Alipay",
        "微信支付" to "WeChat Pay",
        "财付通" to "Tenpay",
        "京东" to "JD",
        "淘宝" to "Taobao",
        "天猫" to "Tmall",
        "拼多多" to "Pinduoduo",
        "抖音" to "Douyin",
        "饿了么" to "Eleme",
        "携程" to "Trip.com",
        "高德" to "Amap",
        "爱奇艺" to "iQIYI",
        "腾讯视频" to "Tencent Video",
        "优酷" to "Youku",
        "芒果TV" to "Mango TV",
        "哔哩哔哩" to "Bilibili",
        "网易云音乐" to "NetEase Cloud Music",
        "QQ音乐" to "QQ Music",
        "百度网盘" to "Baidu Netdisk",
        "中国移动" to "China Mobile",
        "中国联通" to "China Unicom",
        "中国电信" to "China Telecom"
    )

    private val KNOWN_APPS_EN = mapOf(
        "com.tencent.mm" to "WeChat",
        "com.tencent.mobileqq" to "QQ",
        "com.alibaba.android.rimet" to "DingTalk",
        "com.ss.android.lark" to "Feishu",
        "com.tencent.wework" to "WeCom",
        "com.eg.android.AlipayGphone" to "Alipay",
        "com.sankuai.meituan" to "Meituan",
        "com.android.mms" to "SMS",
        "com.vivo.message" to "SMS",
        "com.google.android.apps.messaging" to "Messages"
    )

    private val COMMON_ZH_TO_EN = mapOf(
        "好的" to "Sounds good.",
        "收到" to "Got it.",
        "在吗" to "Are you there?",
        "在路上了" to "I'm on my way.",
        "马上到" to "Almost there.",
        "到了" to "I've arrived.",
        "晚点聊" to "Let's talk later.",
        "等一下" to "Wait a moment.",
        "谢谢" to "Thank you.",
        "没问题" to "No problem."
    )

    fun isPrimarilyEnglish(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val cjkCount = ChineseCorpusProcessor.countCjkChars(trimmed)
        if (cjkCount > 0) return false
        val latinLetters = trimmed.count { it in 'A'..'Z' || it in 'a'..'z' }
        return latinLetters >= 2 && LATIN_WORD_PATTERN.containsMatchIn(trimmed)
    }

    fun lookupCommonPhrase(sanitizedChinese: String): String? {
        val fingerprint = ChineseCorpusProcessor.buildFingerprint(sanitizedChinese)
        return COMMON_ZH_TO_EN[fingerprint]
    }

    fun formatChargeAlert(alert: ChargeAlert, maskAmounts: Boolean): String {
        val merchant = formatMerchantName(alert.merchant)
        val amountPart = alert.amount?.takeIf { !maskAmounts }?.let { formatYuanAmount(it) }

        if (maskAmounts) {
            return when (alert.kind) {
                ChargeKind.FAILED -> merchant?.let { "Payment failed alert from $it." }
                    ?: "Payment failed alert."
                ChargeKind.ONGOING -> merchant?.let { "Ongoing billing alert from $it." }
                    ?: "Ongoing billing alert."
                ChargeKind.AUTO_RENEWAL -> merchant?.let { "Auto-renewal notice from $it." }
                    ?: "Auto-renewal notice."
                ChargeKind.AUTO_DEBIT -> merchant?.let { "Auto-debit notice from $it." }
                    ?: "Auto-debit notice."
                ChargeKind.UPCOMING -> merchant?.let { "Upcoming charge notice from $it." }
                    ?: "Upcoming charge notice."
                ChargeKind.DEDUCTION -> merchant?.let { "Payment notice from $it." }
                    ?: "Payment notice."
            }
        }

        val prefix = when (alert.kind) {
            ChargeKind.DEDUCTION -> "Charge alert"
            ChargeKind.AUTO_RENEWAL -> "Auto-renewal alert"
            ChargeKind.AUTO_DEBIT -> "Auto-debit alert"
            ChargeKind.UPCOMING -> "Upcoming charge notice"
            ChargeKind.FAILED -> "Payment failed"
            ChargeKind.ONGOING -> "Ongoing billing alert"
        }
        return buildString {
            append(prefix)
            if (amountPart != null) {
                append(": ").append(amountPart)
                if (merchant != null) append(" at ").append(merchant)
            } else if (merchant != null) {
                append(" from ").append(merchant)
            }
            append('.')
        }
    }

    fun formatBurstSummary(appLabel: String?, sender: String?, packageName: String): String {
        val cleanApp = spokenAppLabel(packageName, appLabel)
        val cleanSender = sender?.takeIf { isAsciiReadable(it) }
        return when {
            cleanSender != null && cleanApp != null ->
                "Multiple new messages from $cleanSender on $cleanApp."
            cleanSender != null ->
                "Multiple new messages from $cleanSender."
            cleanApp != null ->
                "Multiple new messages on $cleanApp."
            else ->
                "Multiple new messages received."
        }
    }

    fun assembleScript(
        englishBody: String,
        chineseSummary: String?,
        mode: EarPlaybackMode,
        packageName: String,
        appLabel: String?,
        sender: String?,
        isDeterministicAlert: Boolean = false
    ): SpokenBriefingScript {
        val clampedEnglish = clampWords(englishBody.trim(), MAX_SPOKEN_WORDS)
        val englishSpeech = if (isDeterministicAlert) {
            ensureTerminalPunctuation(clampedEnglish)
        } else {
            val lead = buildLeadIn(packageName, appLabel, sender)
            val bodyWithPunct = ensureTerminalPunctuation(clampedEnglish)
            if (lead != null) "$lead: $bodyWithPunct" else bodyWithPunct
        }
        val briefZh = if (mode == EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH) {
            chineseSummary
                ?.trim()
                ?.takeIf { ChineseCorpusProcessor.countCjkChars(it) >= 2 }
                ?.let { clampChineseHint(it) }
        } else {
            null
        }
        return SpokenBriefingScript(
            englishSpeech = englishSpeech,
            chineseHintSpeech = briefZh
        )
    }

    fun clampWords(text: String, maxWords: Int = MAX_SPOKEN_WORDS): String {
        val words = text.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)
        if (words.size <= maxWords) return words.joinToString(" ")
        return words.take(maxWords).joinToString(" ").trimEnd(',', ';', ':') + "."
    }

    internal fun formatMerchantName(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        KNOWN_MERCHANTS_EN[trimmed]?.let { return it }
        KNOWN_MERCHANTS_EN.entries.firstOrNull { (zh, _) ->
            trimmed.contains(zh, ignoreCase = true)
        }?.let { return it.value }
        return trimmed.takeIf(::isAsciiReadable)
    }

    internal fun spokenAppLabel(packageName: String, appLabel: String?): String? {
        KNOWN_APPS_EN[packageName]?.let { return it }
        if (packageName.contains("sms", ignoreCase = true) || packageName.contains("mms", ignoreCase = true)) {
            return "SMS"
        }
        return appLabel?.trim()?.takeIf { it.isNotEmpty() && isAsciiReadable(it) }
    }

    private fun buildLeadIn(packageName: String, appLabel: String?, sender: String?): String? {
        val app = spokenAppLabel(packageName, appLabel)
        val readableSender = sender?.trim()?.takeIf { it.isNotEmpty() && isAsciiReadable(it) }
        return when {
            app != null && readableSender != null && !app.equals(readableSender, ignoreCase = true) ->
                "$app from $readableSender"
            readableSender != null -> "Message from $readableSender"
            app != null -> app
            else -> null
        }
    }

    private fun formatYuanAmount(normalizedAmount: String): String {
        val clean = normalizedAmount.removeSuffix(".00")
        return "$clean yuan"
    }

    private fun ensureTerminalPunctuation(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed
        return if (trimmed.last() in setOf('.', '!', '?')) trimmed else "$trimmed."
    }

    private fun clampChineseHint(text: String): String {
        val cleaned = text.trim()
        return if (cleaned.length <= MAX_ZH_HINT_CHARS) cleaned else cleaned.take(MAX_ZH_HINT_CHARS)
    }

    private fun isAsciiReadable(text: String): Boolean {
        val asciiLetters = text.count { it in 'A'..'Z' || it in 'a'..'z' }
        val hasCjk = ChineseCorpusProcessor.countCjkChars(text) > 0
        return asciiLetters >= 2 && !hasCjk
    }

    const val MAX_SPOKEN_WORDS = 25
    private const val MAX_ZH_HINT_CHARS = 24
}
