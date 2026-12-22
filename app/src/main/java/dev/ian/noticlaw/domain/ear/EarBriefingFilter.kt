package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeRules
import dev.ian.noticlaw.domain.message.ChargeSmsDetector
import dev.ian.noticlaw.domain.message.MessagePatterns
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus

enum class EarFilterRejectReason {
    INCOMPLETE_OBSERVATION,
    PRIORITY_TOO_LOW,
    VERIFICATION_CODE,
    GROUP_CHAT,
    SYSTEM_NOISE_OR_FRAGMENT,
    EMPTY_AFTER_SANITIZATION
}

data class EarBriefingCandidate(
    val notificationKey: String,
    val packageName: String,
    val appName: String?,
    val conversationKey: String,
    val sender: String?,
    val sanitizedText: String,
    val briefChineseSummary: String?,
    val chargeAlert: ChargeAlert?,
    val priority: Priority,
    val postedAt: Long,
    val sanitizedTitle: String? = null,
    val sanitizedContext: String? = null,
    val truncation: TruncationAnalysis = TruncationAnalysis(isTruncated = false),
    /** The source app exposed no readable message text (redacted or media-only). */
    val contentHidden: Boolean = false
)

sealed interface EarFilterOutcome {
    data class Accepted(val candidate: EarBriefingCandidate) : EarFilterOutcome
    data class Rejected(val reason: EarFilterRejectReason) : EarFilterOutcome
}

/**
 * Filters notifications for ear briefing with strict safety guardrails:
 * - Skips empty or structure-only observations; redacted or media-only ones become a
 *   content-free notice (or are skipped when [EarBriefingConfig.announceHiddenContent] is off).
 * - Blocks verification codes by default.
 * - Detects charge alerts deterministically so amounts never pass through an LLM.
 * - Filters noisy group chats and short/system fragments.
 * - Strips PII before returning a candidate.
 */
object EarBriefingFilter {

    private val SYSTEM_NOISE_PATTERNS = listOf(
        Regex("""^\d+\s*条新消息$"""),
        Regex("""^\[?(图片|表情|语音|视频|文件|链接|位置|动画表情|语音通话|视频通话|红包|转账)]?$"""),
        Regex("""^(正在运行|点击查看|点击打开|查看详情|新消息提醒|已连接|正在下载|下载完成|更新可用)[。！!.…]*$"""),
        Regex("""^\d+\s*个联系人发来\s*\d+\s*条消息$"""),
        Regex("""^\[?(photo|image|sticker|voice message|video|file|location)]?$""", RegexOption.IGNORE_CASE)
    )

    private val TRIVIAL_FRAGMENTS = setOf(
        "嗯", "哦", "噢", "啊", "哈", "哈哈", "哈哈哈", "好", "好的", "行", "ok", "okay", "1", "收到"
    )

    private val NOTIFICATION_COUNT_PREFIX = Regex("""^\[\d+条]\s*""")
    private val GROUP_SENDER_LINE = Regex("""^[^\s:：]{1,16}\s*[:：]\s*(.+)$""")
    private val GROUP_TITLE_MARKER = Regex("""\(\d+\)$|（\d+）$|群$""")
    private val MENTION_ME_PATTERN = Regex("""@我|@所有人|@all\b""", RegexOption.IGNORE_CASE)

    fun filter(
        notification: NormalizedNotification,
        decision: NotificationDecision,
        config: EarBriefingConfig,
        chargeRules: ChargeRules = ChargeRules()
    ): EarFilterOutcome {
        val status = notification.observation.status
        if (status == ObservationStatus.EMPTY || status == ObservationStatus.STRUCTURE_ONLY) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.INCOMPLETE_OBSERVATION)
        }
        if (status == ObservationStatus.REDACTED || status == ObservationStatus.MEDIA_ONLY) {
            return if (config.announceHiddenContent) {
                acceptHiddenContent(notification, decision, config)
            } else {
                EarFilterOutcome.Rejected(EarFilterRejectReason.INCOMPLETE_OBSERVATION)
            }
        }

        val rawTitle = notification.displayTitle()?.trim()
        val extractedBody = extractPrimaryBody(notification)
        val rawBody = extractedBody?.text
        val combinedRaw = listOfNotNull(rawTitle, rawBody).joinToString(" ").trim()
        if (combinedRaw.isEmpty()) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.EMPTY_AFTER_SANITIZATION)
        }

        if (MessagePatterns.isVerificationCode(combinedRaw)) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.VERIFICATION_CODE)
        }

        // Charge notices are deterministic alerts and bypass priority/group suppression.
        val chargeAlert = ChargeSmsDetector.detect(
            text = rawBody ?: combinedRaw,
            sender = rawTitle,
            rules = chargeRules
        )
        if (chargeAlert != null) {
            val sanitizedChargeText = EarPiiSanitizer.sanitizeForTranslation(
                input = rawBody ?: combinedRaw,
                maskAmounts = config.maskChargeAmounts
            )
            return EarFilterOutcome.Accepted(
                EarBriefingCandidate(
                    notificationKey = notification.key,
                    packageName = notification.packageName,
                    appName = notification.appName,
                    conversationKey = buildConversationKey(notification.packageName, rawTitle),
                    sender = EarPiiSanitizer.sanitizeSender(rawTitle),
                    sanitizedText = sanitizedChargeText.ifEmpty { chargeAlert.headline() },
                    briefChineseSummary = if (config.maskChargeAmounts) null else chargeAlert.headline(),
                    chargeAlert = chargeAlert,
                    priority = Priority.HIGH,
                    postedAt = notification.postedAt
                )
            )
        }

        if (config.onlyHighPriority && decision.priority != Priority.HIGH) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.PRIORITY_TOO_LOW)
        }

        val effectiveBody = rawBody ?: rawTitle.orEmpty()
        val isGroup = isLikelyGroupChat(notification, rawTitle, effectiveBody)
        val hasDirectMention = MENTION_ME_PATTERN.containsMatchIn(effectiveBody)
        if (config.filterGroupChats && isGroup && !hasDirectMention && decision.priority != Priority.HIGH) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.GROUP_CHAT)
        }

        val unwrappedBody = unwrapNotificationPrefixes(effectiveBody)
        if (SYSTEM_NOISE_PATTERNS.any { it.matches(unwrappedBody) }) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.SYSTEM_NOISE_OR_FRAGMENT)
        }

        val rawTruncation = EarTruncationDetector.detect(
            notification = notification,
            primaryBody = unwrappedBody,
            usedBigText = extractedBody?.fromBigText == true
        )

        val sanitized = EarPiiSanitizer.sanitizeForTranslation(unwrappedBody)
        if (sanitized.isEmpty()) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.EMPTY_AFTER_SANITIZATION)
        }

        val effectiveChars = sanitized.count { it.isLetterOrDigit() || ChineseCorpusProcessor.countCjkChars(it.toString()) > 0 }
        val normalizedLower = sanitized.trimEnd('.', '。', '!', '！', '?', '？').lowercase()
        if (effectiveChars < 2 || normalizedLower in TRIVIAL_FRAGMENTS) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.SYSTEM_NOISE_OR_FRAGMENT)
        }

        val truncation = if (rawTruncation.isTruncated) {
            rawTruncation.copy(
                cleanedFragment = EarTruncationDetector.stripTrailingTruncationMarkers(sanitized)
            )
        } else {
            TruncationAnalysis(isTruncated = false)
        }

        val sender = EarPiiSanitizer.sanitizeSender(
            notification.messages.lastOrNull()?.sender ?: rawTitle
        )
        val sanitizedTitle = rawTitle
            ?.let { EarPiiSanitizer.sanitizeForTranslation(it) }
            ?.takeIf { it.isNotEmpty() && !it.equals(sanitized, ignoreCase = true) }
            ?.take(MAX_CONTEXT_FIELD_CHARS)
        val sanitizedContext = extractSanitizedContext(
            notification = notification,
            primaryBody = unwrappedBody,
            rawTitle = rawTitle
        )
        return EarFilterOutcome.Accepted(
            EarBriefingCandidate(
                notificationKey = notification.key,
                packageName = notification.packageName,
                appName = notification.appName,
                conversationKey = buildConversationKey(notification.packageName, rawTitle),
                sender = sender,
                sanitizedText = sanitized,
                briefChineseSummary = if (ChineseCorpusProcessor.countCjkChars(sanitized) >= 2) {
                    sanitized
                } else {
                    null
                },
                chargeAlert = null,
                priority = decision.priority,
                postedAt = notification.postedAt,
                sanitizedTitle = sanitizedTitle,
                sanitizedContext = sanitizedContext,
                truncation = truncation
            )
        )
    }

    /**
     * Apps such as WeChat with "hide message content" enabled, or photo/voice messages,
     * expose no readable text. Instead of dropping them silently, accept a content-free
     * candidate so the listener hears "New message from WeChat" without any invented detail.
     */
    private fun acceptHiddenContent(
        notification: NormalizedNotification,
        decision: NotificationDecision,
        config: EarBriefingConfig
    ): EarFilterOutcome {
        if (config.onlyHighPriority && decision.priority != Priority.HIGH) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.PRIORITY_TOO_LOW)
        }
        val rawTitle = notification.displayTitle()?.trim()
        val isGroup = isLikelyGroupChat(notification, rawTitle, body = "")
        if (config.filterGroupChats && isGroup && decision.priority != Priority.HIGH) {
            return EarFilterOutcome.Rejected(EarFilterRejectReason.GROUP_CHAT)
        }
        return EarFilterOutcome.Accepted(
            EarBriefingCandidate(
                notificationKey = notification.key,
                packageName = notification.packageName,
                appName = notification.appName,
                conversationKey = buildConversationKey(notification.packageName, rawTitle),
                sender = EarPiiSanitizer.sanitizeSender(
                    notification.messages.lastOrNull()?.sender ?: rawTitle
                ),
                sanitizedText = "",
                briefChineseSummary = null,
                chargeAlert = null,
                priority = decision.priority,
                postedAt = notification.postedAt,
                contentHidden = true
            )
        )
    }
    private data class ExtractedBody(
        val text: String,
        val fromBigText: Boolean
    )

    private fun extractPrimaryBody(notification: NormalizedNotification): ExtractedBody? {
        val lastMessage = notification.messages
            .lastOrNull { !it.text.isNullOrBlank() }
            ?.text
            ?.trim()
        if (!lastMessage.isNullOrEmpty()) return ExtractedBody(lastMessage, fromBigText = false)

        notification.bigText?.trim()?.takeIf(String::isNotEmpty)?.let {
            return ExtractedBody(it, fromBigText = true)
        }
        notification.body?.trim()?.takeIf(String::isNotEmpty)?.let {
            return ExtractedBody(it, fromBigText = false)
        }
        return notification.textLines.lastOrNull(String::isNotBlank)?.trim()?.let {
            ExtractedBody(it, fromBigText = false)
        }
    }

    private fun extractSanitizedContext(
        notification: NormalizedNotification,
        primaryBody: String,
        rawTitle: String?
    ): String? {
        val parts = linkedSetOf<String>()
        fun addCandidate(raw: String?) {
            val cleaned = raw?.let { EarPiiSanitizer.sanitizeForTranslation(it) }.orEmpty()
            if (cleaned.length < 2) return
            if (cleaned.equals(primaryBody, ignoreCase = true)) return
            if (rawTitle != null && cleaned.equals(rawTitle, ignoreCase = true)) return
            parts += cleaned.take(MAX_CONTEXT_FIELD_CHARS)
        }
        addCandidate(notification.subText)
        addCandidate(notification.summaryText)
        if (notification.messages.size >= 2) {
            addCandidate(notification.messages[notification.messages.lastIndex - 1].text)
        } else if (notification.textLines.size >= 2) {
            addCandidate(notification.textLines[notification.textLines.lastIndex - 1])
        }
        if (parts.isEmpty()) return null
        return parts.joinToString(" | ").take(MAX_TOTAL_CONTEXT_CHARS)
    }

    private fun isLikelyGroupChat(
        notification: NormalizedNotification,
        rawTitle: String?,
        body: String
    ): Boolean {
        val distinctSenders = notification.messages
            .mapNotNull { it.sender?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
        if (distinctSenders.size >= 2) return true
        if (rawTitle != null && GROUP_TITLE_MARKER.containsMatchIn(rawTitle)) return true
        // "[3条]" only counts unread messages; WeChat uses it for one-to-one chats too.
        val trimmedBody = NOTIFICATION_COUNT_PREFIX.replace(body.trim(), "")
        if (rawTitle != null && GROUP_SENDER_LINE.matches(trimmedBody)) {
            val prefix = trimmedBody.substringBefore(':').substringBefore('：').trim()
            if (
                prefix.isNotEmpty() &&
                !prefix.equals(rawTitle, ignoreCase = true) &&
                prefix.lowercase() !in URL_SCHEMES
            ) {
                return true
            }
        }
        return false
    }

    private fun unwrapNotificationPrefixes(raw: String): String {
        var text = NOTIFICATION_COUNT_PREFIX.replace(raw.trim(), "").trim()
        GROUP_SENDER_LINE.matchEntire(text)?.let { match ->
            val remainder = match.groupValues[1].trim()
            val prefix = text.substringBefore(':').substringBefore('：').trim().lowercase()
            if (remainder.length >= 2 && prefix !in URL_SCHEMES) {
                text = remainder
            }
        }
        return text
    }

    private fun buildConversationKey(packageName: String, title: String?): String =
        "$packageName|${title?.trim().orEmpty().lowercase()}"

    private val URL_SCHEMES = setOf("http", "https")
    private const val MAX_CONTEXT_FIELD_CHARS = 80
    private const val MAX_TOTAL_CONTEXT_CHARS = 140
}
