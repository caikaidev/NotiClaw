package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import dev.ian.noticlaw.domain.corpus.VocalLabPhrase
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One sentence learned via headphone Learning Broadcast, tagged with source and local date
 * for evening review and future cross-app corpus sync.
 */
data class EveningReviewItem(
    val id: String,
    val date: String,
    val englishSentence: String,
    val keyPhrases: List<String>,
    val chineseMeaning: String?,
    val sourceApp: String,
    val sourcePackage: String?,
    val learningSource: String,
    val spokenAtMillis: Long,
    val heardCount: Int = 1
)

data class EveningReviewBundle(
    val date: String,
    val generatedAtIso: String,
    val items: List<EveningReviewItem>
)

/**
 * Pure formatters for evening review exports (JSON bundle, VocalLab-compatible JSON, Markdown).
 */
object EveningReviewFormatter {

    fun localDateKey(timestampMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(timestampMillis))

    fun fromCorpusItems(
        date: String,
        items: List<CorpusItem>,
        generatedAtIso: String = VocalLabExportFormatter.currentUtcIso()
    ): EveningReviewBundle {
        val reviewItems = items
            .filter { !it.englishText.isNullOrBlank() && EarLanguageGuard.isSafeEnglishSpeech(it.englishText) }
            .map { item ->
                val english = item.englishText!!.trim()
                val phrases = if (item.keyPhrases.isNotEmpty()) {
                    item.keyPhrases
                } else {
                    EarKeyPhraseExtractor.extract(english)
                }
                val appLabel = EarTemplateFormatter.spokenAppLabel(
                    packageName = item.sourcePackage.orEmpty(),
                    appLabel = item.sourceAppName
                ) ?: item.sourceAppName?.takeIf(String::isNotBlank)
                    ?: item.sourcePackage?.takeIf(String::isNotBlank)
                    ?: "Notification"
                EveningReviewItem(
                    id = VocalLabExportFormatter.corpusPhraseId(item.id),
                    date = item.learnedDate ?: date,
                    englishSentence = english,
                    keyPhrases = phrases,
                    chineseMeaning = item.text.takeIf(String::isNotBlank),
                    sourceApp = appLabel,
                    sourcePackage = item.sourcePackage,
                    learningSource = item.learningSource ?: "ear_learning",
                    spokenAtMillis = item.lastSeenAt,
                    heardCount = item.occurrenceCount
                )
            }
        return EveningReviewBundle(
            date = date,
            generatedAtIso = generatedAtIso,
            items = reviewItems
        )
    }

    fun formatJson(bundle: EveningReviewBundle): String {
        val root = JSONObject()
            .put("schemaVersion", 1)
            .put("date", bundle.date)
            .put("generatedAt", bundle.generatedAtIso)
            .put("count", bundle.items.size)
        val arr = JSONArray()
        for (item in bundle.items) {
            val phrasesArr = JSONArray()
            item.keyPhrases.forEach(phrasesArr::put)
            val obj = JSONObject()
                .put("id", item.id)
                .put("date", item.date)
                .put("englishSentence", item.englishSentence)
                .put("keyPhrases", phrasesArr)
                .put("sourceApp", item.sourceApp)
                .put("learningSource", item.learningSource)
                .put("spokenAt", VocalLabExportFormatter.formatUtcIso(item.spokenAtMillis))
                .put("heardCount", item.heardCount)
            if (!item.chineseMeaning.isNullOrBlank()) {
                obj.put("chineseMeaning", item.chineseMeaning)
            }
            if (!item.sourcePackage.isNullOrBlank()) {
                obj.put("sourcePackage", item.sourcePackage)
            }
            arr.put(obj)
        }
        root.put("items", arr)
        return root.toString(2) + "\n"
    }

    fun formatVocalLabJson(bundle: EveningReviewBundle): String {
        val phrases = bundle.items.map { item ->
            val meaning = item.chineseMeaning?.takeIf(String::isNotBlank) ?: item.englishSentence
            val focus = if (item.keyPhrases.isNotEmpty()) {
                "Key phrases: ${item.keyPhrases.joinToString(" / ")} (${item.sourceApp} · ${item.date})"
            } else {
                "${item.sourceApp} · ${item.date}"
            }
            VocalLabPhrase(
                id = item.id,
                titleZh = "${item.sourceApp} · ${item.date}",
                englishText = item.englishSentence,
                chineseMeaning = meaning,
                level = VocalLabLevel.DAILY,
                focusHintZh = focus
            )
        }
        return VocalLabExportFormatter.formatVocalLabJson(phrases, prettyPrint = true)
    }

    fun formatMarkdown(bundle: EveningReviewBundle): String = buildString {
        appendLine("# Evening English Review (${bundle.date})")
        appendLine()
        appendLine("Total learned sentences: ${bundle.items.size}")
        appendLine()
        bundle.items.forEachIndexed { idx, item ->
            appendLine("${idx + 1}. **${item.englishSentence}**")
            if (item.keyPhrases.isNotEmpty()) {
                appendLine("   - Key phrases: ${item.keyPhrases.joinToString(", ") { "`$it`" }}")
            }
            if (!item.chineseMeaning.isNullOrBlank() && item.chineseMeaning != item.englishSentence) {
                appendLine("   - Context: ${item.chineseMeaning}")
            }
            appendLine("   - Source: ${item.sourceApp} · ${item.date} · ${item.learningSource}")
            appendLine()
        }
    }
}
