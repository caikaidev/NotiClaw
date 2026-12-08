package dev.ian.noticlaw.corpus

import android.content.Context
import android.net.Uri
import dev.ian.noticlaw.domain.corpus.CorpusExportFormat
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.BufferedOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class CorpusExportSummary(
    val itemCount: Int,
    val skippedMissingEnglish: Int,
    val skippedDuplicateEnglish: Int,
    val format: CorpusExportFormat
)

/**
 * Exports locally organized Chinese corpus datasets to user-chosen local files
 * in VocalLab's exact JSON format via Android Storage Access Framework
 * (no network, no share intents, zero storage permissions).
 */
class VocalLabCorpusExporter(
    private val context: Context,
    private val repository: CorpusRepository
) {
    suspend fun export(
        destination: Uri,
        format: CorpusExportFormat,
        approvedOnly: Boolean,
        includeId: Boolean,
        includeLevel: Boolean
    ): CorpusExportSummary = withContext(Dispatchers.IO) {
        val items = repository.getItemsForExport(approvedOnly = approvedOnly)
        check(items.isNotEmpty()) {
            "No Chinese corpus items match the selected export filter."
        }
        val plan = VocalLabExportFormatter.buildVocalLabExportPlan(
            items = items,
            includeId = includeId,
            includeLevel = includeLevel
        )
        if (format == CorpusExportFormat.VOCALLAB_JSON) {
            check(plan.phrases.isNotEmpty()) {
                "No items have englishText yet. Generate with model, paste VocalLab JSON, or edit an entry first."
            }
        }
        val generatedAtIso = VocalLabExportFormatter.currentUtcIso()

        val output = requireNotNull(context.contentResolver.openOutputStream(destination, "w")) {
            "Unable to open the selected destination."
        }

        val exportedCount: Int = output.use { stream ->
            when (format) {
                CorpusExportFormat.VOCALLAB_JSON -> {
                    stream.write(
                        VocalLabExportFormatter.formatVocalLabJson(plan.phrases)
                            .toByteArray(Charsets.UTF_8)
                    )
                    plan.phrases.size
                }
                CorpusExportFormat.VOCALLAB_BUNDLE_ZIP -> {
                    ZipOutputStream(BufferedOutputStream(stream)).use { zip ->
                        writeZipText(
                            zip,
                            "README.txt",
                            VocalLabExportFormatter.formatReadme(plan, items.size, generatedAtIso)
                        )
                        writeZipText(
                            zip,
                            "vocallab_phrases.json",
                            VocalLabExportFormatter.formatVocalLabJson(plan.phrases)
                        )
                        writeZipText(
                            zip,
                            "corpus.csv",
                            VocalLabExportFormatter.formatCsv(items)
                        )
                        writeZipText(
                            zip,
                            "sentences.txt",
                            VocalLabExportFormatter.formatPlainText(items, groupedByCategory = false)
                        )
                        val untranslated = items.filter { it.englishText.isNullOrBlank() }.map { it.text }
                        if (untranslated.isNotEmpty()) {
                            writeZipText(
                                zip,
                                "ai_convert_prompt.txt",
                                VocalLabExportFormatter.buildConversionPrompt(untranslated)
                            )
                        }
                    }
                    items.size
                }
                CorpusExportFormat.CSV -> {
                    stream.write(
                        VocalLabExportFormatter.formatCsv(items).toByteArray(Charsets.UTF_8)
                    )
                    items.size
                }
                CorpusExportFormat.PLAIN_TEXT -> {
                    stream.write(
                        VocalLabExportFormatter.formatPlainText(items, groupedByCategory = false)
                            .toByteArray(Charsets.UTF_8)
                    )
                    items.size
                }
            }
        }

        Timber.i(
            "event=vocallab_corpus_exported format=%s exported=%d missingEn=%d dupEn=%d",
            format.name,
            exportedCount,
            plan.missingEnglishCount,
            plan.duplicateEnglishCount
        )
        CorpusExportSummary(
            itemCount = exportedCount,
            skippedMissingEnglish = plan.missingEnglishCount,
            skippedDuplicateEnglish = plan.duplicateEnglishCount,
            format = format
        )
    }

    fun suggestedFileName(format: CorpusExportFormat): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val base = when (format) {
            CorpusExportFormat.VOCALLAB_JSON -> "vocallab-phrases-$stamp"
            CorpusExportFormat.VOCALLAB_BUNDLE_ZIP -> "vocallab-corpus-bundle-$stamp"
            CorpusExportFormat.CSV -> "vocallab-corpus-$stamp"
            CorpusExportFormat.PLAIN_TEXT -> "vocallab-sentences-$stamp"
        }
        return "$base.${format.extension}"
    }

    private fun writeZipText(zip: ZipOutputStream, entryName: String, content: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }
}
