package dev.ian.noticlaw.diagnostics

import android.util.JsonWriter
import dev.ian.noticlaw.domain.notification.NotificationMedia
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import java.io.StringWriter

/**
 * Preserves every normalized notification field used by the current analysis pipeline.
 */
object NormalizedNotificationJson {
    fun encode(notification: NormalizedNotification): String {
        val output = StringWriter()
        JsonWriter(output).use { writer ->
            writer.beginObject()
            writer.name("schemaVersion").value(1)
            writer.name("key").value(notification.key)
            writer.name("packageName").value(notification.packageName)
            writer.name("appName").value(notification.appName)
            writer.name("postedAt").value(notification.postedAt)

            writer.name("fields").beginObject()
            writer.name("title").value(notification.title)
            writer.name("titleBig").value(notification.titleBig)
            writer.name("body").value(notification.body)
            writer.name("bigText").value(notification.bigText)
            writer.name("subText").value(notification.subText)
            writer.name("summaryText").value(notification.summaryText)
            writer.name("infoText").value(notification.infoText)
            writer.name("tickerText").value(notification.tickerText)
            writer.endObject()

            writer.name("textLines").beginArray()
            notification.textLines.forEach(writer::value)
            writer.endArray()

            writer.name("messages").beginArray()
            notification.messages.forEach { message ->
                writer.beginObject()
                writer.name("sender").value(message.sender)
                writer.name("text").value(message.text)
                writer.name("dataMimeType").value(message.dataMimeType)
                writer.name("dataUri").value(message.dataUri)
                writer.endObject()
            }
            writer.endArray()

            writer.name("media").beginArray()
            notification.media.forEach { media ->
                writer.beginObject()
                writer.name("type").value(media.type)
                when (media) {
                    is NotificationMedia.BigPicture ->
                        writer.name("contentDescription").value(media.contentDescription)
                    is NotificationMedia.IconRef -> Unit
                    is NotificationMedia.MessageAttachment -> {
                        writer.name("mimeType").value(media.mimeType)
                        writer.name("uri").value(media.uri)
                    }
                }
                writer.endObject()
            }
            writer.endArray()

            writer.name("richText").beginObject()
            notification.richText.forEach { (field, metadata) ->
                writer.name(field).beginObject()
                writer.name("hadSpans").value(metadata.hadSpans)
                writer.name("spanTypes").beginArray()
                metadata.spanTypes.forEach(writer::value)
                writer.endArray()
                writer.endObject()
            }
            writer.endObject()

            writer.name("observation").beginObject()
            writer.name("status").value(notification.observation.status.name)
            writer.name("textAvailable").value(notification.observation.textAvailable)
            writer.name("messagingHistoryAvailable")
                .value(notification.observation.messagingHistoryAvailable)
            writer.name("mediaAvailable").value(notification.observation.mediaAvailable)
            writer.name("customRemoteViews").value(notification.observation.customRemoteViews)
            writer.name("possiblyTruncated").value(notification.observation.possiblyTruncated)
            writer.name("completeness").value(notification.observation.completeness.name)
            writer.name("reasons").beginArray()
            notification.observation.reasons.forEach(writer::value)
            writer.endArray()
            writer.endObject()

            writer.name("eligibility").beginObject()
            writer.name("mayClassify").value(notification.eligibility.mayClassify)
            writer.name("maySummarize").value(notification.eligibility.maySummarize)
            writer.name("mayAutoDismiss").value(notification.eligibility.mayAutoDismiss)
            writer.name("reason").value(notification.eligibility.reason)
            writer.endObject()
            writer.endObject()
        }
        return output.toString()
    }
}
