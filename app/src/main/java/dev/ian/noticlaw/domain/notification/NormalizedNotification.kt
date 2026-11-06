package dev.ian.noticlaw.domain.notification

enum class ObservationStatus {
    COMPLETE,
    PARTIAL,
    REDACTED,
    STRUCTURE_ONLY,
    MEDIA_ONLY,
    POSSIBLY_TRUNCATED,
    EMPTY
}

enum class ContentCompleteness {
    UNKNOWN,
    LIKELY_COMPLETE,
    POSSIBLY_TRUNCATED,
    KNOWN_TRUNCATED
}

data class RichTextMeta(
    val hadSpans: Boolean,
    val spanTypes: Set<String> = emptySet()
)

data class NormalizedMessage(
    val sender: String?,
    val text: String?,
    val dataMimeType: String? = null,
    val dataUri: String? = null
)

sealed interface NotificationMedia {
    val type: String

    data class IconRef(
        override val type: String
    ) : NotificationMedia

    data class BigPicture(
        val contentDescription: String?
    ) : NotificationMedia {
        override val type: String = "big_picture"
    }

    data class MessageAttachment(
        val mimeType: String,
        val uri: String?
    ) : NotificationMedia {
        override val type: String = "message_attachment"
    }
}

data class ObservationQuality(
    val status: ObservationStatus,
    val textAvailable: Boolean,
    val messagingHistoryAvailable: Boolean,
    val mediaAvailable: Boolean,
    val customRemoteViews: Boolean,
    val possiblyTruncated: Boolean,
    val completeness: ContentCompleteness,
    val reasons: List<String>
)

data class AnalysisEligibility(
    val mayClassify: Boolean,
    val maySummarize: Boolean,
    val mayAutoDismiss: Boolean,
    val reason: String?
)

data class NormalizedNotification(
    val key: String,
    val packageName: String,
    val appName: String?,
    val title: String?,
    val titleBig: String?,
    val body: String?,
    val bigText: String?,
    val subText: String?,
    val summaryText: String?,
    val infoText: String?,
    val tickerText: String?,
    val textLines: List<String>,
    val messages: List<NormalizedMessage>,
    val media: List<NotificationMedia>,
    val richText: Map<String, RichTextMeta>,
    val observation: ObservationQuality,
    val postedAt: Long,
    /** Zero-based SIM slot; only known for messages received via the SMS broadcast. */
    val simSlot: Int? = null
) {
    val eligibility: AnalysisEligibility
        get() = when (observation.status) {
            ObservationStatus.COMPLETE -> AnalysisEligibility(
                mayClassify = true,
                maySummarize = true,
                mayAutoDismiss = true,
                reason = null
            )
            ObservationStatus.PARTIAL -> AnalysisEligibility(
                mayClassify = true,
                maySummarize = true,
                mayAutoDismiss = false,
                reason = "Only partially observable notification content is available."
            )
            ObservationStatus.POSSIBLY_TRUNCATED -> AnalysisEligibility(
                mayClassify = true,
                maySummarize = true,
                mayAutoDismiss = false,
                reason = "The source notification may have truncated its content."
            )
            ObservationStatus.REDACTED -> AnalysisEligibility(
                mayClassify = false,
                maySummarize = false,
                mayAutoDismiss = false,
                reason = "The source app exposed redacted placeholder text."
            )
            ObservationStatus.STRUCTURE_ONLY -> AnalysisEligibility(
                mayClassify = false,
                maySummarize = false,
                mayAutoDismiss = false,
                reason = "Only notification structure is observable."
            )
            ObservationStatus.MEDIA_ONLY -> AnalysisEligibility(
                mayClassify = false,
                maySummarize = false,
                mayAutoDismiss = false,
                reason = "Only media metadata is observable."
            )
            ObservationStatus.EMPTY -> AnalysisEligibility(
                mayClassify = false,
                maySummarize = false,
                mayAutoDismiss = false,
                reason = "The source app exposed no usable content."
            )
        }

    fun displayTitle(): String? = titleBig?.takeIf(String::isNotBlank)
        ?: title?.takeIf(String::isNotBlank)

    fun displayContent(): String {
        val lines = buildList {
            subText?.takeIf(String::isNotBlank)?.let { add("Subtext: $it") }
            summaryText?.takeIf(String::isNotBlank)?.let { add("Summary: $it") }
            bigText?.takeIf(String::isNotBlank)?.let { add(it) }
                ?: body?.takeIf(String::isNotBlank)?.let { add(it) }
            textLines.filter(String::isNotBlank).forEach(::add)
            messages.forEach { message ->
                val messageText = message.text?.takeIf(String::isNotBlank)
                    ?: message.dataMimeType?.let { "[$it attachment]" }
                if (messageText != null) {
                    add(message.sender?.let { "$it: $messageText" } ?: messageText)
                }
            }
            if (isEmpty()) {
                add(observation.reasons.firstOrNull() ?: "No textual content available.")
            }
        }
        return lines.distinct().joinToString("\n")
    }
}
