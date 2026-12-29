package dev.ian.noticlaw.corpus

import android.content.Context
import android.net.Uri
import dev.ian.noticlaw.domain.ear.EveningReviewBundle
import dev.ian.noticlaw.domain.ear.EveningReviewFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

enum class EveningReviewExportFormat(
    val mimeType: String,
    val extension: String
) {
    REVIEW_JSON("application/json", "json"),
    VOCALLAB_JSON("application/json", "json"),
    MARKDOWN("text/markdown", "md")
}

data class EveningReviewExportSummary(
    val date: String,
    val itemCount: Int,
    val format: EveningReviewExportFormat
)

/**
 * Exports sentences heard via Ear Learning Broadcast (tagged with source and local date)
 * to a user-chosen local file via Android SAF for evening review or VocalLab import.
 */
class EveningReviewExporter(
    private val context: Context,
    private val corpusRepository: CorpusRepository
) {
    suspend fun exportForDate(
        destination: Uri,
        date: String = EveningReviewFormatter.localDateKey(System.currentTimeMillis()),
        format: EveningReviewExportFormat = EveningReviewExportFormat.REVIEW_JSON,
        fallbackToRecentIfTodayEmpty: Boolean = true
    ): EveningReviewExportSummary = withContext(Dispatchers.IO) {
        var bundle = corpusRepository.buildEveningReviewBundle(date)
        if (bundle.items.isEmpty() && fallbackToRecentIfTodayEmpty) {
            bundle = corpusRepository.buildRecentEveningReviewBundle()
        }
        check(bundle.items.isNotEmpty()) {
            "No learning broadcast sentences recorded yet."
        }
        val payload = formatBundle(bundle, format)
        val output = requireNotNull(context.contentResolver.openOutputStream(destination, "w")) {
            "Unable to open the selected destination."
        }
        output.use { stream ->
            stream.write(payload.toByteArray(Charsets.UTF_8))
        }
        Timber.i(
            "event=ear_evening_review_exported date=%s format=%s count=%d",
            bundle.date,
            format.name,
            bundle.items.size
        )
        EveningReviewExportSummary(
            date = bundle.date,
            itemCount = bundle.items.size,
            format = format
        )
    }

    fun suggestedFileName(
        date: String = EveningReviewFormatter.localDateKey(System.currentTimeMillis()),
        format: EveningReviewExportFormat = EveningReviewExportFormat.REVIEW_JSON
    ): String {
        val prefix = when (format) {
            EveningReviewExportFormat.REVIEW_JSON -> "noticlaw-evening-review"
            EveningReviewExportFormat.VOCALLAB_JSON -> "noticlaw-vocallab-review"
            EveningReviewExportFormat.MARKDOWN -> "noticlaw-evening-review"
        }
        return "$prefix-$date.${format.extension}"
    }

    private fun formatBundle(
        bundle: EveningReviewBundle,
        format: EveningReviewExportFormat
    ): String = when (format) {
        EveningReviewExportFormat.REVIEW_JSON -> EveningReviewFormatter.formatJson(bundle)
        EveningReviewExportFormat.VOCALLAB_JSON -> EveningReviewFormatter.formatVocalLabJson(bundle)
        EveningReviewExportFormat.MARKDOWN -> EveningReviewFormatter.formatMarkdown(bundle)
    }
}
