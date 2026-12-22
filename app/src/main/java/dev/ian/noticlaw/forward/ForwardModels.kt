package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.MessagePatterns
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import java.security.MessageDigest

enum class ForwardTargetType {
    BARK,
    WEBHOOK,
    TELEGRAM
}

enum class ForwardSource {
    NOTIFICATION,
    SMS_BROADCAST,
    TEST
}

/** Built-in content categories, selectable without writing a regex. */
enum class ForwardPreset(val pattern: Regex) {
    VERIFICATION_CODE(MessagePatterns.VERIFICATION_CODE),
    URGENT_NOTICE(MessagePatterns.URGENT_NOTICE)
}

/**
 * Conditions are ANDed, except content: when [presets] or [keywordPattern] is set,
 * the text must match any selected preset or the keyword regex; a blank / empty condition does not restrict. A rule
 * without targets never matches.
 */
data class ForwardRule(
    val packages: Set<String> = emptySet(),
    val senderPattern: String = "",
    val keywordPattern: String = "",
    val presets: Set<ForwardPreset> = emptySet(),
    val onlyWhenLockedOrScreenOff: Boolean = false,
    /**
     * With [onlyWhenLockedOrScreenOff], wait this long and send only if the user
     * still has not unlocked the phone or acted on the notification.
     */
    val confirmDelaySeconds: Int = DEFAULT_CONFIRM_DELAY_SECONDS,
    /** With [onlyWhenLockedOrScreenOff], require the phone to have been away this long. */
    val minAwayMinutes: Int = 0,
    /** Forward only decisions at or above this priority; null ignores the AI decision. */
    val minPriority: Priority? = null,
    val targets: Set<ForwardTargetType> = emptySet()
) {
    val confirmDelayMillis: Long
        get() = if (onlyWhenLockedOrScreenOff) confirmDelaySeconds.coerceAtLeast(0) * 1_000L else 0L

    val minAwayMillis: Long
        get() = if (onlyWhenLockedOrScreenOff) minAwayMinutes.coerceAtLeast(0) * 60_000L else 0L

    /** The first invalid regex, or null when both patterns compile. */
    fun invalidPattern(): String? = listOf(senderPattern, keywordPattern)
        .firstOrNull { it.isNotBlank() && compilePattern(it) == null }
}

const val DEFAULT_CONFIRM_DELAY_SECONDS = 10

internal fun compilePattern(pattern: String): Regex? =
    runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()

data class ForwardMessage(
    val title: String?,
    val body: String,
    val sender: String?,
    val packageName: String,
    val appName: String?,
    val timestamp: Long,
    val simSlot: Int? = null,
    val source: ForwardSource = ForwardSource.NOTIFICATION,
    val notificationKey: String? = null,
    /** Set when the text is a charge / renewal / auto-debit notice. */
    val charge: ChargeAlert? = null
) {
    val isVerificationCode: Boolean
        get() = MessagePatterns.isVerificationCode(body)

    /**
     * Hash of the message text only, so the notification and SMS-broadcast paths
     * of the same message collapse to one signature.
     */
    val contentHash: String
        get() = sha256Hex(body.trim().replace(WHITESPACE, " "))

    companion object {
        private val WHITESPACE = Regex("\\s+")

        fun from(notification: NormalizedNotification): ForwardMessage {
            val latest = notification.messages.lastOrNull { !it.text.isNullOrBlank() }
            val body = latest?.text
                ?: notification.bigText?.takeIf(String::isNotBlank)
                ?: notification.body?.takeIf(String::isNotBlank)
                ?: notification.textLines.filter(String::isNotBlank).joinToString("\n")
                    .takeIf(String::isNotBlank)
                ?: notification.displayContent()
            return ForwardMessage(
                title = notification.displayTitle(),
                body = body,
                sender = latest?.sender ?: notification.displayTitle(),
                packageName = notification.packageName,
                appName = notification.appName,
                timestamp = notification.postedAt,
                simSlot = notification.simSlot,
                notificationKey = notification.key,
                source = if (notification.packageName == SmsNotifications.PACKAGE_NAME) {
                    ForwardSource.SMS_BROADCAST
                } else {
                    ForwardSource.NOTIFICATION
                }
            )
        }

        private fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(32)
    }
}

internal const val SMS_SOURCE_LABEL = "短信"
internal const val UNKNOWN_SOURCE_LABEL = "未知应用"

/** Where the message came from: the app (or package) name, or SMS, plus the SIM slot when known. */
internal fun ForwardMessage.sourceLabel(): String {
    val name = if (source == ForwardSource.SMS_BROADCAST) {
        SMS_SOURCE_LABEL
    } else {
        appName.trimmedOrNull() ?: packageName.trimmedOrNull() ?: UNKNOWN_SOURCE_LABEL
    }
    return simSlot?.let { "$name SIM ${it + 1}" } ?: name
}

/**
 * The original notification title. The sender is added after it when it names someone
 * else (a group chat title and the member who wrote), and replaces it when the title is missing.
 */
internal fun ForwardMessage.originalSubject(): String? {
    val originalTitle = title.trimmedOrNull()
    val originalSender = sender.trimmedOrNull()
    return when {
        originalTitle == null -> originalSender
        originalSender == null || originalTitle.contains(originalSender) -> originalTitle
        else -> "$originalTitle · $originalSender"
    }
}

/**
 * Title line shared by the chat-style targets: `[source] subject`, so the receiving side can
 * tell the forwarding app apart from the original content. Charge notices lead with the
 * amount and merchant so they show in a banner.
 */
internal fun ForwardMessage.forwardHeading(): String {
    val heading = buildString {
        append('[').append(sourceLabel()).append(']')
        originalSubject()?.let { append(' ').append(it) }
    }
    val alert = charge ?: return heading
    return "【${alert.headline()}】$heading"
}

private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf(String::isNotEmpty)

/** Appended to forwarded verification codes; the code itself is never altered. */
const val VERIFICATION_CODE_SAFETY_NOTICE =
    "安全提示：验证码仅限本人使用，切勿告知他人；如非本人操作请忽略并检查账户安全。"

/** Body text with the safety notice added for verification codes. */
internal fun ForwardMessage.bodyWithNotices(): String =
    if (isVerificationCode) "$body\n\n$VERIFICATION_CODE_SAFETY_NOTICE" else body

data class ForwardPlan(
    val message: ForwardMessage,
    val targets: List<ForwardTargetType>,
    val delayMillis: Long = 0L,
    /** Charge notices skip the confirm delay and run as expedited work. */
    val highPriority: Boolean = false
)

internal fun ForwardRule.matchesPriority(priority: Priority): Boolean =
    minPriority == null || priority.ordinal <= minPriority.ordinal
