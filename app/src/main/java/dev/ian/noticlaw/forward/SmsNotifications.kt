package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.notification.ContentCompleteness
import dev.ian.noticlaw.domain.notification.NormalizedMessage
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationQuality
import dev.ian.noticlaw.domain.notification.ObservationStatus

/** Adapts an SMS received by broadcast to the notification pipeline. */
object SmsNotifications {
    const val PACKAGE_NAME = "sms.broadcast"

    fun from(
        sender: String,
        body: String,
        receivedAt: Long,
        simSlot: Int?
    ): NormalizedNotification = NormalizedNotification(
        key = "$PACKAGE_NAME:$receivedAt:${sender.hashCode()}",
        packageName = PACKAGE_NAME,
        appName = "SMS",
        title = sender,
        titleBig = null,
        body = body,
        bigText = null,
        subText = null,
        summaryText = null,
        infoText = null,
        tickerText = null,
        textLines = emptyList(),
        messages = listOf(NormalizedMessage(sender = sender, text = body)),
        media = emptyList(),
        richText = emptyMap(),
        observation = ObservationQuality(
            status = ObservationStatus.COMPLETE,
            textAvailable = true,
            messagingHistoryAvailable = false,
            mediaAvailable = false,
            customRemoteViews = false,
            possiblyTruncated = false,
            completeness = ContentCompleteness.LIKELY_COMPLETE,
            reasons = emptyList()
        ),
        postedAt = receivedAt,
        simSlot = simSlot
    )
}
