package dev.ian.noticlaw.domain.notification

import android.app.Notification
import android.content.Context
import android.os.Build
import android.service.notification.StatusBarNotification
import android.text.Spanned
import androidx.core.app.NotificationCompat

class NotificationExtractor(
    private val context: Context
) {
    fun extract(sbn: StatusBarNotification): NormalizedNotification {
        val notification = sbn.notification
        val extras = notification.extras
        val richText = mutableMapOf<String, RichTextMeta>()

        fun text(key: String): String? {
            val value = extras.getCharSequence(key) ?: return null
            if (value is Spanned) {
                richText[key] = RichTextMeta(
                    hadSpans = true,
                    spanTypes = value.getSpans(0, value.length, Any::class.java)
                        .mapTo(linkedSetOf()) { it.javaClass.simpleName }
                )
            }
            return value.toString().takeIf(String::isNotBlank)
        }

        val title = text(Notification.EXTRA_TITLE)
        val titleBig = text(Notification.EXTRA_TITLE_BIG)
        val body = text(Notification.EXTRA_TEXT)
        val bigText = text(Notification.EXTRA_BIG_TEXT)
        val subText = text(Notification.EXTRA_SUB_TEXT)
        val summaryText = text(Notification.EXTRA_SUMMARY_TEXT)
        val infoText = text(Notification.EXTRA_INFO_TEXT)
        val tickerText = notification.tickerText?.toString()?.takeIf(String::isNotBlank)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
            .orEmpty()

        val messagingStyle =
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        val messages = messagingStyle?.messages.orEmpty().map { message ->
            NormalizedMessage(
                sender = message.person?.name?.toString()?.takeIf(String::isNotBlank),
                text = message.text?.toString()?.takeIf(String::isNotBlank),
                dataMimeType = message.dataMimeType,
                dataUri = message.dataUri?.toString()
            )
        }

        val media = buildList {
            if (notification.smallIcon != null) {
                add(NotificationMedia.IconRef("small_icon"))
            }
            if (notification.getLargeIcon() != null) {
                add(NotificationMedia.IconRef("large_icon"))
            }
            if (
                extras.containsKey(Notification.EXTRA_PICTURE) ||
                extras.containsKey(Notification.EXTRA_PICTURE_ICON)
            ) {
                val description = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    text(Notification.EXTRA_PICTURE_CONTENT_DESCRIPTION)
                } else {
                    null
                }
                add(NotificationMedia.BigPicture(description))
            }
            messages.filter { it.dataMimeType != null }.forEach { message ->
                add(
                    NotificationMedia.MessageAttachment(
                        mimeType = requireNotNull(message.dataMimeType),
                        uri = message.dataUri
                    )
                )
            }
        }

        val customRemoteViews = hasCustomRemoteViews(notification)
        val contentText = buildList {
            addAll(listOfNotNull(body, bigText, subText, summaryText, infoText, tickerText))
            addAll(textLines)
            addAll(messages.mapNotNull(NormalizedMessage::text))
        }
        val allText = buildList {
            addAll(listOfNotNull(title, titleBig, body, bigText, subText, summaryText, infoText, tickerText))
            addAll(textLines)
            addAll(messages.mapNotNull(NormalizedMessage::text))
        }
        val textAvailable = allText.any(String::isNotBlank)
        val redacted = contentText.isNotEmpty() && contentText.all(::isRedactedPlaceholder)
        val possiblyTruncated = allText.any(::looksTruncated)
        val status = when {
            redacted -> ObservationStatus.REDACTED
            !textAvailable && media.any { it !is NotificationMedia.IconRef } ->
                ObservationStatus.MEDIA_ONLY
            !textAvailable && customRemoteViews -> ObservationStatus.STRUCTURE_ONLY
            !textAvailable -> ObservationStatus.EMPTY
            possiblyTruncated -> ObservationStatus.POSSIBLY_TRUNCATED
            else -> ObservationStatus.PARTIAL
        }
        val reasons = buildList {
            when (status) {
                ObservationStatus.REDACTED ->
                    add("The source app exposed only generic or redacted text.")
                ObservationStatus.MEDIA_ONLY ->
                    add("The notification contains media but no textual description.")
                ObservationStatus.STRUCTURE_ONLY ->
                    add("The notification uses a custom layout without standard text fields.")
                ObservationStatus.EMPTY ->
                    add("No standard text or media fields were exposed.")
                ObservationStatus.POSSIBLY_TRUNCATED ->
                    add("One or more source text fields appear truncated.")
                ObservationStatus.PARTIAL ->
                    add("Android notifications cannot prove that source content is complete.")
                ObservationStatus.COMPLETE -> Unit
            }
            if (customRemoteViews) {
                add("A custom RemoteViews layout is present; extraction is best effort.")
            }
        }

        return NormalizedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = resolveAppName(sbn.packageName),
            title = title,
            titleBig = titleBig,
            body = body,
            bigText = bigText,
            subText = subText,
            summaryText = summaryText,
            infoText = infoText,
            tickerText = tickerText,
            textLines = textLines,
            messages = messages,
            media = media,
            richText = richText,
            observation = ObservationQuality(
                status = status,
                textAvailable = textAvailable,
                messagingHistoryAvailable = messages.isNotEmpty(),
                mediaAvailable = media.isNotEmpty(),
                customRemoteViews = customRemoteViews,
                possiblyTruncated = possiblyTruncated,
                completeness = if (possiblyTruncated) {
                    ContentCompleteness.POSSIBLY_TRUNCATED
                } else {
                    ContentCompleteness.UNKNOWN
                },
                reasons = reasons
            ),
            postedAt = sbn.postTime
        )
    }

    private fun resolveAppName(packageName: String): String? = runCatching {
        val applicationInfo = context.packageManager.getApplicationInfo(packageName, 0)
        context.packageManager.getApplicationLabel(applicationInfo).toString()
    }.getOrNull()

    private fun isRedactedPlaceholder(value: String): Boolean {
        val normalized = value.trim().lowercase()
        return normalized in REDACTED_PLACEHOLDERS
    }

    private fun looksTruncated(value: String): Boolean {
        val normalized = value.trim()
        return normalized.endsWith("…") ||
            normalized.endsWith("...") ||
            normalized.endsWith("查看更多") ||
            normalized.endsWith("view more", ignoreCase = true)
    }

    @Suppress("DEPRECATION")
    private fun hasCustomRemoteViews(notification: Notification): Boolean =
        notification.contentView != null ||
            notification.bigContentView != null ||
            notification.headsUpContentView != null

    private companion object {
        val REDACTED_PLACEHOLDERS = setOf(
            "你收到了一条消息",
            "收到一条新消息",
            "new message",
            "you have a new message",
            "message content hidden",
            "content hidden"
        )
    }
}
