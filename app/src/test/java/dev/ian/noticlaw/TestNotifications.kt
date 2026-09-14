package dev.ian.noticlaw

import dev.ian.noticlaw.domain.notification.ContentCompleteness
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationQuality
import dev.ian.noticlaw.domain.notification.ObservationStatus

fun testNotification(
    status: ObservationStatus = ObservationStatus.PARTIAL,
    packageName: String = "com.example.chat",
    title: String? = "Family",
    body: String? = "Please call me now"
): NormalizedNotification = NormalizedNotification(
    key = "key",
    packageName = packageName,
    appName = "Example",
    title = title,
    titleBig = null,
    body = body,
    bigText = null,
    subText = null,
    summaryText = null,
    infoText = null,
    tickerText = null,
    textLines = emptyList(),
    messages = emptyList(),
    media = emptyList(),
    richText = emptyMap(),
    observation = ObservationQuality(
        status = status,
        textAvailable = body != null || title != null,
        messagingHistoryAvailable = false,
        mediaAvailable = false,
        customRemoteViews = false,
        possiblyTruncated = status == ObservationStatus.POSSIBLY_TRUNCATED,
        completeness = ContentCompleteness.UNKNOWN,
        reasons = listOf("test observation")
    ),
    postedAt = 1L
)
