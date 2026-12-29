package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind

data class SpokenBriefingScript(
    val englishSpeech: String,
    val chineseHintSpeech: String? = null,
    val keyPhrases: List<String> = emptyList(),
    val segments: List<SpeechSegment> = emptyList(),
    val isLearningMode: Boolean = false
) {
    fun effectiveSegments(defaultRate: Float): List<SpeechSegment> =
        if (segments.isNotEmpty()) {
            segments
        } else {
            listOf(
                SpeechSegment(
                    text = englishSpeech,
                    speedMultiplier = defaultRate,
                    pauseAfterMillis = 0L,
                    kind = SpeechSegmentKind.NORMAL
                )
            )
        }
}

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

    private val KNOWN_ZH_TOPICS_EN = linkedMapOf(
        "快递柜" to "a parcel locker",
        "菜鸟驿站" to "a package pickup",
        "快递" to "a package delivery",
        "包裹" to "a package delivery",
        "外卖" to "a food delivery",
        "骑手" to "a food delivery",
        "航班" to "a flight update",
        "机票" to "a flight ticket",
        "高铁" to "a train trip",
        "火车" to "a train trip",
        "车票" to "a ticket update",
        "会议" to "a meeting",
        "评审" to "a review meeting",
        "审批" to "an approval request",
        "报销" to "an expense request",
        "账单" to "a bill notice",
        "还款" to "a repayment reminder",
        "退款" to "a refund update",
        "订单" to "an order update",
        "打车" to "a ride update",
        "司机" to "a ride update",
        "暴雨" to "a weather alert",
        "台风" to "a weather alert",
        "天气" to "a weather update",
        "日程" to "a calendar reminder",
        "提醒" to "a reminder",
        "预约" to "an appointment",
        "挂号" to "a medical appointment",
        "体检" to "a health checkup",
        "系统更新" to "a system update",
        "密码" to "an account security notice"
    )

    private val DANGLING_KEYPOINT_SUFFIX = Regex(
        """\b(?:and|or|but|because|with|from|about|into|the|a|an|of|to|for|at|by|on|in|your|our|their)$""",
        RegexOption.IGNORE_CASE
    )

    fun isPrimarilyEnglish(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (EarLanguageGuard.containsCjk(trimmed)) return false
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

    /**
     * Topic-aware A2-B1 English learning template used when cloud/local AI rewriting is
     * unavailable or skipped for sensitive classes. Guarantees natural everyday English
     * and never stays silent or leaks Chinese.
     */
    fun formatLearningFallback(candidate: EarBriefingCandidate): LearningRewriteOutput {
        val app = spokenAppLabel(candidate.packageName, candidate.appName)
        val combined = listOfNotNull(
            candidate.sanitizedTitle,
            candidate.sanitizedText,
            candidate.sanitizedContext
        ).joinToString(" ")

        val topicTemplate: Pair<String, List<String>>? = when {
            combined.contains("快递柜") || combined.contains("菜鸟驿站") || combined.contains("丰巢") ->
                "Your package is ready to pick up at the locker." to listOf("ready to", "pick up")
            combined.contains("快递") || combined.contains("包裹") || combined.contains("派送") ->
                "Your package update is here. Please check your phone." to listOf("package update", "check your phone")
            combined.contains("外卖") || combined.contains("骑手") ->
                "Your food delivery is on the way. Please get ready." to listOf("food delivery", "on the way")
            combined.contains("会议") || combined.contains("评审") ->
                (if (app != null) "You have a meeting update on $app. Please check the time." else "You have a meeting update. Please check the time.") to
                    listOf("meeting update", "check the time")
            combined.contains("航班") || combined.contains("机票") ->
                "There is an update about your flight. Please check your phone." to listOf("flight update", "check your phone")
            combined.contains("高铁") || combined.contains("火车") || combined.contains("车票") ->
                "There is an update about your train trip. Please check the time." to listOf("train trip", "check the time")
            combined.contains("打车") || combined.contains("司机") ->
                "Your ride is almost here. Please get ready." to listOf("almost here", "get ready")
            combined.contains("暴雨") || combined.contains("台风") || combined.contains("天气") ->
                "There is a weather alert today. Please stay safe." to listOf("weather alert", "stay safe")
            combined.contains("日程") || combined.contains("提醒") || combined.contains("预约") ->
                "You have a reminder coming up soon. Please check your schedule." to listOf("coming up soon", "check your schedule")
            combined.contains("退款") || combined.contains("订单") ->
                "There is an update on your order. Please check your phone." to listOf("order update", "check your phone")
            combined.contains("账单") || combined.contains("还款") || combined.contains("扣款") || combined.contains("扣费") ->
                "You have a new payment notice. Please check your phone." to listOf("payment notice", "check your phone")
            combined.contains("挂号") || combined.contains("体检") ->
                "You have a medical appointment reminder. Please check the time." to listOf("appointment reminder", "check the time")
            else -> null
        }

        if (topicTemplate != null) {
            return LearningRewriteOutput(
                sentence = topicTemplate.first,
                keyPhrases = topicTemplate.second
            )
        }

        val importance = if (candidate.priority == dev.ian.noticlaw.domain.analyzer.Priority.HIGH) {
            "an important message"
        } else {
            "a new message"
        }
        val source = buildSourcePhrase(candidate.packageName, candidate.appName, candidate.sender)
        val sentence = when {
            source != null -> "You have $importance from $source. Please check your phone."
            else -> "You have $importance. Please check your phone."
        }
        return LearningRewriteOutput(
            sentence = ensureTerminalPunctuation(clampWords(sentence, MAX_LEARNING_SPOKEN_WORDS)),
            keyPhrases = listOf("check your phone")
        )
    }

    /**
     * Pure English template prompt used when translation is unavailable (e.g., cold local model,
     * timeout, or non-English model output rejected) so English-only mode never falls back to Chinese.
     */
    fun formatTranslationUnavailableNotice(
        packageName: String,
        appLabel: String?,
        sender: String?,
        isHighPriority: Boolean = false
    ): String {
        val source = buildSourcePhrase(packageName, appLabel, sender)
        val prefix = if (isHighPriority) "Important message" else "New message"
        return if (source != null) {
            "$prefix from $source. Translation is unavailable."
        } else {
            "$prefix received. Translation is unavailable."
        }
    }

    /**
     * Content-free notice for notifications whose app hides the message text (or sends only
     * media). Never guesses at content.
     */
    fun formatHiddenContentNotice(
        packageName: String,
        appLabel: String?,
        sender: String?,
        isHighPriority: Boolean = false
    ): String {
        val source = buildSourcePhrase(packageName, appLabel, sender)
        val prefix = if (isHighPriority) "Important message" else "New message"
        return if (source != null) {
            "$prefix from $source. Check your phone for details."
        } else {
            "$prefix received. Check your phone for details."
        }
    }
    /**
     * Deterministic, zero-latency English-only fallback for truncated notifications when the
     * local AI model is cold, timed out, or unavailable.
     *
     * Combines safe English source, title, and extractable key points (or deterministic topic
     * keywords for untranslated Chinese) without fabricating details or leaking Chinese text.
     */
    fun formatTruncatedFallback(candidate: EarBriefingCandidate): String {
        val source = buildSourcePhrase(candidate.packageName, candidate.appName, candidate.sender)
        val keyPoint = extractSafeEnglishKeyPoint(candidate)
        val raw = when {
            source != null && keyPoint != null ->
                "Incomplete message from $source about $keyPoint."
            source != null ->
                "Incomplete message from $source. Check your phone for details."
            keyPoint != null ->
                "Incomplete message about $keyPoint."
            else ->
                "Incomplete message received. Check your phone for details."
        }
        return ensureTerminalPunctuation(clampWords(raw, MAX_SPOKEN_WORDS))
    }

    fun buildSourcePhrase(packageName: String, appLabel: String?, sender: String?): String? {
        val app = spokenAppLabel(packageName, appLabel)
        val readableSender = sender?.trim()?.takeIf { it.isNotEmpty() && isAsciiReadable(it) }
        return when {
            readableSender != null && app != null && !readableSender.equals(app, ignoreCase = true) ->
                "$readableSender on $app"
            readableSender != null -> readableSender
            app != null -> app
            else -> null
        }
    }

    internal fun extractSafeEnglishKeyPoint(candidate: EarBriefingCandidate): String? {
        val rawFragment = candidate.truncation.cleanedFragment
            .ifBlank { EarTruncationDetector.stripTrailingTruncationMarkers(candidate.sanitizedText) }
        val englishTitle = candidate.sanitizedTitle
            ?.let(EarTruncationDetector::stripTrailingTruncationMarkers)
            ?.takeIf { title ->
                EarLanguageGuard.isSafeEnglishSpeech(title) &&
                    !title.equals(candidate.sender, ignoreCase = true) &&
                    !title.equals(spokenAppLabel(candidate.packageName, candidate.appName), ignoreCase = true)
            }

        if (EarLanguageGuard.isSafeEnglishSpeech(rawFragment)) {
            val cleanedBody = cleanKeyPointClause(rawFragment, MAX_FALLBACK_KEYPOINT_WORDS)
            if (cleanedBody != null) {
                if (englishTitle != null && !cleanedBody.contains(englishTitle, ignoreCase = true)) {
                    val combined = "$englishTitle, $cleanedBody"
                    return cleanKeyPointClause(combined, MAX_FALLBACK_KEYPOINT_WORDS) ?: cleanedBody
                }
                return cleanedBody
            }
        }

        if (englishTitle != null) {
            return cleanKeyPointClause(englishTitle, MAX_FALLBACK_KEYPOINT_WORDS)
        }

        // For untranslatable Chinese truncated messages, map unambiguous high-signal topics
        // deterministically without invoking an LLM or leaking any Chinese characters.
        val combinedChinese = listOfNotNull(
            candidate.sanitizedTitle,
            candidate.sanitizedText,
            candidate.sanitizedContext
        ).joinToString(" ")
        return KNOWN_ZH_TOPICS_EN.entries
            .firstOrNull { (zhKeyword, _) -> combinedChinese.contains(zhKeyword) }
            ?.value
    }

    private fun cleanKeyPointClause(raw: String, maxWords: Int): String? {
        var text = EarTruncationDetector.stripTrailingTruncationMarkers(raw)
            .replace(Regex("""["'“”`()\[\]{}]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('.', '!', '?', ',', ';', ':')
            .trim()
        if (!EarLanguageGuard.isSafeEnglishSpeech(text)) return null

        val words = text.split(Regex("""\s+""")).filter(String::isNotEmpty)
        text = words.take(maxWords).joinToString(" ")
        // Trim dangling trailing English prepositions/conjunctions after clamping.
        repeat(2) {
            val trimmed = DANGLING_KEYPOINT_SUFFIX.replace(text, "").trim().trimEnd(',', ';', ':').trim()
            if (trimmed.isNotEmpty() && EarLanguageGuard.isSafeEnglishSpeech(trimmed)) {
                text = trimmed
            }
        }
        return text.takeIf { EarLanguageGuard.isSafeEnglishSpeech(it) }
    }

    fun assembleScript(
        englishBody: String,
        chineseSummary: String?,
        mode: EarPlaybackMode,
        packageName: String,
        appLabel: String?,
        sender: String?,
        isDeterministicAlert: Boolean = false,
        hasBuiltInLeadIn: Boolean = false
    ): SpokenBriefingScript {
        val clampedEnglish = clampWords(englishBody.trim(), MAX_SPOKEN_WORDS)
        val englishSpeech = if (isDeterministicAlert || hasBuiltInLeadIn) {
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
        val hasCjk = EarLanguageGuard.containsCjk(text)
        return asciiLetters >= 2 && !hasCjk
    }

    const val MAX_SPOKEN_WORDS = 25
    const val MAX_LEARNING_SPOKEN_WORDS = 34
    private const val MAX_FALLBACK_KEYPOINT_WORDS = 12
    private const val MAX_ZH_HINT_CHARS = 24
}
