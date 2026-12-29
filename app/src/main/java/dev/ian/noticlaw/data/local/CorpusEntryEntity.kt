package dev.ian.noticlaw.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusDifficulty
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.CorpusStyle
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabLevel

/**
 * Stores locally collected Chinese utterances and their organized VocalLab English phrase fields.
 */
@Entity(
    tableName = "corpus_entries",
    indices = [
        Index(value = ["fingerprint"], unique = true),
        Index(value = ["learnedDate"])
    ]
)
data class CorpusEntryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val fingerprint: String,
    val text: String,
    val titleZh: String = "",
    val englishText: String? = null,
    val vocalLabLevel: String? = null,
    val ipaUs: String? = null,
    val ipaUk: String? = null,
    val focusHintZh: String? = null,
    val chunksJson: String? = null,
    val category: String,
    val difficulty: String,
    val style: String,
    val status: String,
    val cjkCharCount: Int,
    val estimatedDurationSec: Double,
    val tags: String,
    val qualityScore: Int,
    val sourcePackage: String? = null,
    val sourceAppName: String? = null,
    val occurrenceCount: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = System.currentTimeMillis(),
    // Keep the v11 learning metadata intact when updating rows from ear builds.
    val learnedDate: String? = null,
    val keyPhrasesJson: String? = null,
    val learningSource: String? = null
) {
    fun toDomain(): CorpusItem = CorpusItem(
        id = id,
        text = text,
        titleZh = titleZh.ifBlank { ChineseCorpusProcessor.deriveShortTitleZh(text) },
        englishText = englishText?.trim()?.takeIf(String::isNotEmpty),
        vocalLabLevel = VocalLabLevel.fromJsonValue(vocalLabLevel),
        ipaUs = ipaUs?.trim()?.takeIf(String::isNotEmpty),
        ipaUk = ipaUk?.trim()?.takeIf(String::isNotEmpty),
        focusHintZh = focusHintZh?.trim()?.takeIf(String::isNotEmpty),
        chunks = VocalLabExportFormatter.decodeChunksJson(chunksJson),
        fingerprint = fingerprint,
        category = CorpusCategory.fromCode(category),
        difficulty = CorpusDifficulty.fromCode(difficulty),
        style = CorpusStyle.fromCode(style),
        status = CorpusStatus.fromCode(status),
        cjkCharCount = cjkCharCount,
        estimatedDurationSec = estimatedDurationSec,
        tags = tags.split(',').map(String::trim).filter(String::isNotEmpty),
        qualityScore = qualityScore,
        sourcePackage = sourcePackage,
        sourceAppName = sourceAppName,
        occurrenceCount = occurrenceCount,
        createdAt = createdAt,
        lastSeenAt = lastSeenAt,
        learnedDate = learnedDate?.trim()?.takeIf(String::isNotEmpty),
        keyPhrases = VocalLabExportFormatter.decodeChunksJson(keyPhrasesJson),
        learningSource = learningSource?.trim()?.takeIf(String::isNotEmpty)
    )
}
