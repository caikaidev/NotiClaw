package dev.ian.noticlaw.corpus

import dev.ian.noticlaw.data.local.CorpusEntryEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.corpus.CorpusCandidate
import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusCollectionScope
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import dev.ian.noticlaw.domain.corpus.VocalLabPhrase
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EveningReviewBundle
import dev.ian.noticlaw.domain.ear.EveningReviewFormatter
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber

data class CorpusOrganizeReport(
    val promotedToApproved: Int,
    val deduplicatedRemoved: Int,
    val recategorized: Int,
    val excludedLowQuality: Int
)

data class CorpusImportReport(
    val addedCount: Int,
    val deduplicatedCount: Int
)

data class VocalLabMergeReport(
    val updatedCount: Int,
    val addedCount: Int,
    val skippedCount: Int
)

/**
 * Coordinates local collection, deduplication, historical backfill, manual import,
 * VocalLab JSON merge, and automatic organization of Chinese corpus entries.
 */
class CorpusRepository(
    private val database: NotiClawDatabase,
    private val configStore: CorpusConfigStore
) {
    private val corpusDao = database.corpusDao()
    private val rawDao = database.rawNotificationDao()

    fun observeAllItems(): Flow<List<CorpusItem>> =
        corpusDao.observeAll().map { entities -> entities.map(CorpusEntryEntity::toDomain) }

    fun observeActiveCount(): Flow<Int> = corpusDao.observeActiveCount()

    fun observeApprovedCount(): Flow<Int> = corpusDao.observeApprovedCount()

    fun observeLearnedCountForDate(date: String): Flow<Int> =
        corpusDao.observeLearnedCountForDate(date)

    fun observeLearnedItemsForDate(date: String): Flow<List<CorpusItem>> =
        corpusDao.observeByLearnedDate(date).map { list -> list.map(CorpusEntryEntity::toDomain) }

    suspend fun buildEveningReviewBundle(date: String): EveningReviewBundle = withContext(Dispatchers.IO) {
        val items = corpusDao.getByLearnedDate(date).map(CorpusEntryEntity::toDomain)
        EveningReviewFormatter.fromCorpusItems(date = date, items = items)
    }

    suspend fun buildRecentEveningReviewBundle(limit: Int = 100): EveningReviewBundle =
        withContext(Dispatchers.IO) {
            val today = EveningReviewFormatter.localDateKey(System.currentTimeMillis())
            val items = corpusDao.getRecentLearned(limit).map(CorpusEntryEntity::toDomain)
            EveningReviewFormatter.fromCorpusItems(date = today, items = items)
        }

    fun shouldCollectFromUnmonitored(): Boolean {
        val current = configStore.config.value
        return current.collectionEnabled && current.scope == CorpusCollectionScope.ALL_APPS
    }

    suspend fun collectFromNotification(
        notification: NormalizedNotification,
        isMonitoredApp: Boolean
    ): Int = withContext(Dispatchers.IO) {
        val current = configStore.config.value
        if (!current.collectionEnabled) return@withContext 0
        if (current.scope == CorpusCollectionScope.MONITORED_ONLY && !isMonitoredApp) {
            return@withContext 0
        }

        val candidates = ChineseCorpusProcessor.extractFromNotification(
            notification = notification,
            options = current.toExtractionOptions()
        )
        if (candidates.isEmpty()) return@withContext 0

        val report = upsertCandidates(
            candidates = candidates,
            sourcePackage = notification.packageName,
            sourceAppName = notification.appName,
            timestamp = notification.postedAt,
            autoApprove = current.autoApproveHighQuality
        )
        Timber.d(
            "event=corpus_collected package=%s added=%d dedup=%d",
            notification.packageName,
            report.addedCount,
            report.deduplicatedCount
        )
        report.addedCount
    }

    suspend fun importFromCapturedHistory(): CorpusImportReport = withContext(Dispatchers.IO) {
        val current = configStore.config.value
        val options = current.toExtractionOptions()
        val rawRows = rawDao.getAllForExport()
        var added = 0
        var dedup = 0
        for (row in rawRows) {
            if (row.observationStatus in SKIPPED_OBSERVATION_STATUSES) continue
            val segments = buildList {
                if (row.content.isNotBlank()) add(row.content)
                row.title?.takeIf { ChineseCorpusProcessor.countCjkChars(it) >= 8 }?.let(::add)
            }
            val candidates = ChineseCorpusProcessor.extractFromRawText(
                rawSegments = segments,
                packageName = row.packageName,
                options = options
            )
            if (candidates.isEmpty()) continue
            val report = upsertCandidates(
                candidates = candidates,
                sourcePackage = row.packageName,
                sourceAppName = row.appName,
                timestamp = row.timestamp,
                autoApprove = current.autoApproveHighQuality
            )
            added += report.addedCount
            dedup += report.deduplicatedCount
        }
        Timber.i("event=corpus_history_import_completed added=%d dedup=%d", added, dedup)
        CorpusImportReport(addedCount = added, deduplicatedCount = dedup)
    }

    suspend fun importManualText(rawText: String): CorpusImportReport = withContext(Dispatchers.IO) {
        val current = configStore.config.value
        val candidates = ChineseCorpusProcessor.extractFromRawText(
            rawSegments = listOf(rawText),
            packageName = null,
            options = current.toExtractionOptions()
        )
        if (candidates.isEmpty()) return@withContext CorpusImportReport(0, 0)
        upsertCandidates(
            candidates = candidates,
            sourcePackage = "manual",
            sourceAppName = null,
            timestamp = System.currentTimeMillis(),
            autoApprove = true
        )
    }

    /**
     * Parses a VocalLab JSON array (`[...]` or `{"phrases": [...]}`) and merges entries into
     * the local corpus by matching Chinese fingerprints first, or inserting new rows.
     */
    suspend fun mergeVocalLabJson(rawJson: String): VocalLabMergeReport = withContext(Dispatchers.IO) {
        val phrases = VocalLabExportFormatter.parseVocalLabJson(rawJson)
        if (phrases.isEmpty()) return@withContext VocalLabMergeReport(0, 0, 0)
        mergeVocalLabPhrases(phrases)
    }

    suspend fun mergeVocalLabPhrases(phrases: List<VocalLabPhrase>): VocalLabMergeReport =
        withContext(Dispatchers.IO) {
            var updated = 0
            var added = 0
            var skipped = 0
            val now = System.currentTimeMillis()

            for (phrase in phrases) {
                val chinese = phrase.chineseMeaning.trim()
                val english = phrase.englishText.trim()
                if (chinese.isEmpty() || english.isEmpty()) {
                    skipped++
                    continue
                }
                val fingerprint = ChineseCorpusProcessor.buildFingerprint(chinese)
                if (fingerprint.isEmpty()) {
                    skipped++
                    continue
                }
                val validChunks = VocalLabExportFormatter.validatedChunks(english, phrase.chunks)
                val existing = corpusDao.findByFingerprint(fingerprint)
                if (existing != null) {
                    val merged = existing.copy(
                        titleZh = phrase.titleZh.trim().ifEmpty { existing.titleZh },
                        englishText = english,
                        vocalLabLevel = phrase.level.jsonValue ?: existing.vocalLabLevel,
                        ipaUs = phrase.ipaUs ?: existing.ipaUs,
                        ipaUk = phrase.ipaUk ?: existing.ipaUk,
                        focusHintZh = phrase.focusHintZh ?: existing.focusHintZh,
                        chunksJson = VocalLabExportFormatter.encodeChunksJson(validChunks)
                            ?: existing.chunksJson,
                        status = CorpusStatus.APPROVED.code,
                        lastSeenAt = now
                    )
                    corpusDao.update(merged)
                    updated++
                } else {
                    val candidate = ChineseCorpusProcessor.analyzeSingleText(
                        text = chinese,
                        options = configStore.config.value.toExtractionOptions().copy(
                            minCjkChars = 2,
                            minCjkRatio = 0.15
                        )
                    )
                    val category = when (phrase.level) {
                        VocalLabLevel.WORK -> CorpusCategory.WORK_OFFICE
                        VocalLabLevel.DAILY -> CorpusCategory.DAILY_CHAT
                        VocalLabLevel.IELTS -> CorpusCategory.TECH_LEARNING
                        VocalLabLevel.ANCHOR -> CorpusCategory.NEWS_INFO
                        VocalLabLevel.IMPORTED -> candidate?.category ?: CorpusCategory.OTHER
                    }
                    val rowId = corpusDao.insertIgnore(
                        CorpusEntryEntity(
                            fingerprint = fingerprint,
                            text = chinese,
                            titleZh = phrase.titleZh.trim()
                                .ifEmpty { ChineseCorpusProcessor.deriveShortTitleZh(chinese) },
                            englishText = english,
                            vocalLabLevel = phrase.level.jsonValue,
                            ipaUs = phrase.ipaUs,
                            ipaUk = phrase.ipaUk,
                            focusHintZh = phrase.focusHintZh,
                            chunksJson = VocalLabExportFormatter.encodeChunksJson(validChunks),
                            category = category.code,
                            difficulty = candidate?.difficulty?.code ?: "medium",
                            style = candidate?.style?.code ?: "statement",
                            status = CorpusStatus.APPROVED.code,
                            cjkCharCount = candidate?.cjkCharCount
                                ?: ChineseCorpusProcessor.countCjkChars(chinese),
                            estimatedDurationSec = candidate?.estimatedDurationSec ?: 2.5,
                            tags = candidate?.tags?.joinToString(",") ?: "zh-CN,${category.code}",
                            qualityScore = candidate?.qualityScore ?: 90,
                            sourcePackage = "vocallab_import",
                            sourceAppName = null,
                            occurrenceCount = 1,
                            createdAt = now,
                            lastSeenAt = now
                        )
                    )
                    if (rowId != -1L) added++ else skipped++
                }
            }
            Timber.i(
                "event=vocallab_json_merged updated=%d added=%d skipped=%d",
                updated,
                added,
                skipped
            )
            VocalLabMergeReport(updatedCount = updated, addedCount = added, skippedCount = skipped)
        }

    suspend fun applyVocalLabPhraseToItem(id: Long, phrase: VocalLabPhrase): Boolean =
        withContext(Dispatchers.IO) {
            val existing = corpusDao.findById(id) ?: return@withContext false
            val english = phrase.englishText.trim()
            if (english.isEmpty()) return@withContext false
            val validChunks = VocalLabExportFormatter.validatedChunks(english, phrase.chunks)
            corpusDao.update(
                existing.copy(
                    titleZh = phrase.titleZh.trim().ifEmpty { existing.titleZh },
                    englishText = english,
                    vocalLabLevel = phrase.level.jsonValue ?: existing.vocalLabLevel,
                    ipaUs = phrase.ipaUs,
                    ipaUk = phrase.ipaUk,
                    focusHintZh = phrase.focusHintZh,
                    chunksJson = VocalLabExportFormatter.encodeChunksJson(validChunks),
                    status = CorpusStatus.APPROVED.code
                )
            )
            true
        }

    /**
     * Re-evaluates all locally stored corpus items: cleans text according to current options,
     * removes duplicates, refreshes categories/difficulty/duration/titleZh, auto-approves
     * high-quality pending sentences, and marks low-quality fragments as excluded.
     */
    suspend fun autoOrganizeLocalCorpus(): CorpusOrganizeReport = withContext(Dispatchers.IO) {
        val current = configStore.config.value
        val options = current.toExtractionOptions()
        val allEntries = corpusDao.getAllSnapshot()

        var promoted = 0
        var dedupRemoved = 0
        var recategorized = 0
        var excluded = 0
        val seenFingerprints = HashSet<String>()

        for (entry in allEntries) {
            val candidate = ChineseCorpusProcessor.analyzeSingleText(
                text = entry.text,
                packageName = entry.sourcePackage,
                options = options
            )
            if (candidate == null) {
                if (entry.status != CorpusStatus.EXCLUDED.code) {
                    corpusDao.updateStatus(entry.id, CorpusStatus.EXCLUDED.code)
                    excluded++
                }
                continue
            }

            if (!seenFingerprints.add(candidate.fingerprint)) {
                corpusDao.deleteById(entry.id)
                dedupRemoved++
                continue
            }

            val currentStatus = CorpusStatus.fromCode(entry.status)
            val updatedStatus = when {
                currentStatus == CorpusStatus.PENDING &&
                    (current.autoApproveHighQuality && candidate.autoApproved || !entry.englishText.isNullOrBlank()) -> {
                    promoted++
                    CorpusStatus.APPROVED
                }
                else -> currentStatus
            }

            val currentCategory = CorpusCategory.fromCode(entry.category)
            val updatedCategory = if (currentCategory == CorpusCategory.OTHER && candidate.category != CorpusCategory.OTHER) {
                recategorized++
                candidate.category
            } else {
                currentCategory
            }

            val updatedEntity = entry.copy(
                fingerprint = candidate.fingerprint,
                text = candidate.text,
                titleZh = entry.titleZh.ifBlank { candidate.titleZh },
                category = updatedCategory.code,
                difficulty = candidate.difficulty.code,
                style = candidate.style.code,
                status = updatedStatus.code,
                cjkCharCount = candidate.cjkCharCount,
                estimatedDurationSec = candidate.estimatedDurationSec,
                tags = candidate.tags.joinToString(","),
                qualityScore = candidate.qualityScore
            )
            if (updatedEntity != entry) {
                runCatching { corpusDao.update(updatedEntity) }
                    .onFailure { Timber.w(it, "event=corpus_organize_update_skipped id=%d", entry.id) }
            }
        }

        Timber.i(
            "event=corpus_auto_organized promoted=%d dedup=%d recategorized=%d excluded=%d",
            promoted,
            dedupRemoved,
            recategorized,
            excluded
        )
        CorpusOrganizeReport(
            promotedToApproved = promoted,
            deduplicatedRemoved = dedupRemoved,
            recategorized = recategorized,
            excludedLowQuality = excluded
        )
    }

    suspend fun updateStatus(id: Long, status: CorpusStatus) = withContext(Dispatchers.IO) {
        corpusDao.updateStatus(id, status.code)
    }

    suspend fun updateVocalLabItem(
        id: Long,
        titleZh: String,
        chineseMeaning: String,
        englishText: String?,
        level: VocalLabLevel,
        ipaUs: String?,
        ipaUk: String?,
        focusHintZh: String?,
        chunks: List<String>,
        category: CorpusCategory
    ): Boolean = withContext(Dispatchers.IO) {
        val existing = corpusDao.findById(id) ?: return@withContext false
        val cleanedZh = chineseMeaning.trim()
        if (cleanedZh.isEmpty()) return@withContext false
        val cjkCount = ChineseCorpusProcessor.countCjkChars(cleanedZh)
        if (cjkCount < 2) return@withContext false
        val fingerprint = ChineseCorpusProcessor.buildFingerprint(cleanedZh)
        val duplicate = corpusDao.findByFingerprint(fingerprint)
        if (duplicate != null && duplicate.id != id) {
            return@withContext false
        }
        val cleanedEn = englishText?.trim()?.takeIf(String::isNotEmpty)
        val validChunks = if (cleanedEn != null) {
            VocalLabExportFormatter.validatedChunks(cleanedEn, chunks)
        } else {
            emptyList()
        }
        val candidate = ChineseCorpusProcessor.analyzeSingleText(
            text = cleanedZh,
            packageName = existing.sourcePackage,
            options = configStore.config.value.toExtractionOptions().copy(
                minCjkChars = 2,
                minCjkRatio = 0.2
            )
        )
        val updated = existing.copy(
            text = cleanedZh,
            titleZh = titleZh.trim().ifEmpty { ChineseCorpusProcessor.deriveShortTitleZh(cleanedZh) },
            englishText = cleanedEn,
            vocalLabLevel = level.jsonValue,
            ipaUs = ipaUs?.trim()?.takeIf(String::isNotEmpty),
            ipaUk = ipaUk?.trim()?.takeIf(String::isNotEmpty),
            focusHintZh = focusHintZh?.trim()?.takeIf(String::isNotEmpty),
            chunksJson = VocalLabExportFormatter.encodeChunksJson(validChunks),
            fingerprint = fingerprint,
            category = category.code,
            difficulty = candidate?.difficulty?.code ?: existing.difficulty,
            style = candidate?.style?.code ?: existing.style,
            cjkCharCount = candidate?.cjkCharCount ?: cjkCount,
            estimatedDurationSec = candidate?.estimatedDurationSec ?: existing.estimatedDurationSec,
            tags = candidate?.tags?.joinToString(",") ?: existing.tags,
            qualityScore = candidate?.qualityScore ?: existing.qualityScore,
            status = if (cleanedEn != null && existing.status == CorpusStatus.PENDING.code) {
                CorpusStatus.APPROVED.code
            } else {
                existing.status
            }
        )
        corpusDao.update(updated)
        true
    }

    suspend fun deleteItem(id: Long) = withContext(Dispatchers.IO) {
        corpusDao.deleteById(id)
    }

    suspend fun purgeExcluded(): Int = withContext(Dispatchers.IO) {
        corpusDao.deleteExcluded()
    }

    suspend fun getItemsForExport(approvedOnly: Boolean): List<CorpusItem> = withContext(Dispatchers.IO) {
        corpusDao.getAllSnapshot()
            .map(CorpusEntryEntity::toDomain)
            .filter { item ->
                if (approvedOnly) {
                    item.status == CorpusStatus.APPROVED
                } else {
                    item.status != CorpusStatus.EXCLUDED
                }
            }
    }

    /**
     * Looks up an already-translated English sentence in `corpus_entries` by Chinese fingerprint
     * so Ear Briefing can reuse existing translations at zero latency.
     */
    suspend fun findCachedEnglishByFingerprint(fingerprint: String): String? =
        withContext(Dispatchers.IO) {
            if (fingerprint.isBlank()) return@withContext null
            corpusDao.findByFingerprint(fingerprint)
                ?.englishText
                ?.trim()
                ?.takeIf(String::isNotEmpty)
        }

    /**
     * Writes an Ear Briefing Chinese/English pair back into `corpus_entries` so listened
     * notifications become reusable cache entries and VocalLab speaking material.
     */
    suspend fun recordEarBriefingTranslation(
        chineseText: String,
        englishText: String,
        sourcePackage: String,
        sourceAppName: String?,
        timestamp: Long
    ) = withContext(Dispatchers.IO) {
        val cleanedZh = chineseText.trim()
        val cleanedEn = englishText.trim()
        if (cleanedZh.isEmpty() || cleanedEn.isEmpty()) return@withContext
        val fingerprint = ChineseCorpusProcessor.buildFingerprint(cleanedZh)
        if (fingerprint.isEmpty()) return@withContext

        val existing = corpusDao.findByFingerprint(fingerprint)
        if (existing != null) {
            if (existing.englishText.isNullOrBlank()) {
                val updatedTags = existing.tags
                    .split(',')
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .plus("ear_briefing")
                    .distinct()
                    .joinToString(",")
                corpusDao.update(
                    existing.copy(
                        englishText = cleanedEn,
                        tags = updatedTags,
                        occurrenceCount = existing.occurrenceCount + 1,
                        lastSeenAt = maxOf(existing.lastSeenAt, timestamp),
                        status = if (existing.status == CorpusStatus.PENDING.code) {
                            CorpusStatus.APPROVED.code
                        } else {
                            existing.status
                        }
                    )
                )
            } else {
                corpusDao.recordOccurrence(existing.id, maxOf(existing.lastSeenAt, timestamp))
            }
            return@withContext
        }

        val candidate = ChineseCorpusProcessor.analyzeSingleText(
            text = cleanedZh,
            packageName = sourcePackage,
            options = configStore.config.value.toExtractionOptions().copy(
                minCjkChars = 2,
                minCjkRatio = 0.2
            )
        ) ?: return@withContext

        val tags = (candidate.tags + "ear_briefing").distinct().joinToString(",")
        corpusDao.insertIgnore(
            CorpusEntryEntity(
                fingerprint = candidate.fingerprint,
                text = candidate.text,
                titleZh = candidate.titleZh,
                englishText = cleanedEn,
                category = candidate.category.code,
                difficulty = candidate.difficulty.code,
                style = candidate.style.code,
                status = CorpusStatus.APPROVED.code,
                cjkCharCount = candidate.cjkCharCount,
                estimatedDurationSec = candidate.estimatedDurationSec,
                tags = tags,
                qualityScore = candidate.qualityScore,
                sourcePackage = sourcePackage,
                sourceAppName = sourceAppName,
                occurrenceCount = 1,
                createdAt = timestamp,
                lastSeenAt = timestamp
            )
        )
    }

    /**
     * Deposits a spoken Learning Broadcast sentence into `corpus_entries` tagged with
     * its source app, local date (`YYYY-MM-DD`), key phrases, and rewrite origin so it
     * is immediately available for evening review export and future sync.
     */
    suspend fun recordEarLearningSentence(
        sourceText: String,
        englishSentence: String,
        keyPhrases: List<String>,
        sourcePackage: String,
        sourceAppName: String?,
        learningSource: String,
        timestamp: Long
    ) = withContext(Dispatchers.IO) {
        val cleanedEn = englishSentence.trim()
        if (cleanedEn.isEmpty() || !EarLanguageGuard.isSafeEnglishSpeech(cleanedEn)) return@withContext
        val cleanedSource = sourceText.trim().ifEmpty { cleanedEn }
        val dateKey = EveningReviewFormatter.localDateKey(timestamp)
        val safePhrases = keyPhrases.filter(EarLanguageGuard::isSafeEnglishSpeech).distinct()
        val phrasesJson = VocalLabExportFormatter.encodeChunksJson(safePhrases)

        val fingerprint = ChineseCorpusProcessor.buildFingerprint(cleanedSource)
            .ifEmpty { "en_${cleanedEn.lowercase().replace(Regex("""[^a-z0-9]+"""), "_").take(48)}" }
        val existing = corpusDao.findByFingerprint(fingerprint)
        val sourceTag = "src:${sourceAppName?.trim()?.takeIf(String::isNotEmpty) ?: sourcePackage}"
        val dateTag = "date:$dateKey"

        if (existing != null) {
            val updatedTags = existing.tags
                .split(',')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .plus(listOf("ear_learning", dateTag, sourceTag))
                .distinct()
                .joinToString(",")
            corpusDao.update(
                existing.copy(
                    englishText = cleanedEn,
                    learnedDate = dateKey,
                    keyPhrasesJson = phrasesJson ?: existing.keyPhrasesJson,
                    learningSource = learningSource,
                    focusHintZh = if (safePhrases.isNotEmpty()) {
                        "Key phrases: ${safePhrases.joinToString(" / ")}"
                    } else {
                        existing.focusHintZh
                    },
                    tags = updatedTags,
                    occurrenceCount = existing.occurrenceCount + 1,
                    lastSeenAt = maxOf(existing.lastSeenAt, timestamp),
                    status = if (existing.status == CorpusStatus.PENDING.code) {
                        CorpusStatus.APPROVED.code
                    } else {
                        existing.status
                    }
                )
            )
            return@withContext
        }

        val cjkCount = ChineseCorpusProcessor.countCjkChars(cleanedSource)
        val candidate = if (cjkCount >= 2) {
            ChineseCorpusProcessor.analyzeSingleText(
                text = cleanedSource,
                packageName = sourcePackage,
                options = configStore.config.value.toExtractionOptions().copy(
                    minCjkChars = 2,
                    minCjkRatio = 0.15
                )
            )
        } else {
            null
        }
        val title = candidate?.titleZh
            ?: sourceAppName?.takeIf(String::isNotBlank)?.let { "$it · $dateKey" }
            ?: "Learning · $dateKey"
        val tags = ((candidate?.tags ?: listOf("en-US", "daily_chat")) + listOf("ear_learning", dateTag, sourceTag))
            .distinct()
            .joinToString(",")
        val focusHint = safePhrases.takeIf { it.isNotEmpty() }?.let { "Key phrases: ${it.joinToString(" / ")}" }

        corpusDao.insertIgnore(
            CorpusEntryEntity(
                fingerprint = fingerprint,
                text = candidate?.text ?: cleanedSource,
                titleZh = title,
                englishText = cleanedEn,
                vocalLabLevel = VocalLabLevel.DAILY.jsonValue,
                focusHintZh = focusHint,
                category = candidate?.category?.code ?: CorpusCategory.DAILY_CHAT.code,
                difficulty = candidate?.difficulty?.code ?: "short",
                style = candidate?.style?.code ?: "statement",
                status = CorpusStatus.APPROVED.code,
                cjkCharCount = candidate?.cjkCharCount ?: cjkCount,
                estimatedDurationSec = candidate?.estimatedDurationSec ?: 3.0,
                tags = tags,
                qualityScore = candidate?.qualityScore ?: 90,
                sourcePackage = sourcePackage,
                sourceAppName = sourceAppName,
                occurrenceCount = 1,
                createdAt = timestamp,
                lastSeenAt = timestamp,
                learnedDate = dateKey,
                keyPhrasesJson = phrasesJson,
                learningSource = learningSource
            )
        )
    }

    private suspend fun upsertCandidates(
        candidates: List<CorpusCandidate>,
        sourcePackage: String?,
        sourceAppName: String?,
        timestamp: Long,
        autoApprove: Boolean
    ): CorpusImportReport {
        var added = 0
        var dedup = 0
        for (candidate in candidates) {
            val existing = corpusDao.findByFingerprint(candidate.fingerprint)
            if (existing != null) {
                corpusDao.recordOccurrence(existing.id, maxOf(existing.lastSeenAt, timestamp))
                dedup++
                continue
            }
            val initialStatus = if (autoApprove && candidate.autoApproved) {
                CorpusStatus.APPROVED
            } else {
                CorpusStatus.PENDING
            }
            val rowId = corpusDao.insertIgnore(
                CorpusEntryEntity(
                    fingerprint = candidate.fingerprint,
                    text = candidate.text,
                    titleZh = candidate.titleZh,
                    category = candidate.category.code,
                    difficulty = candidate.difficulty.code,
                    style = candidate.style.code,
                    status = initialStatus.code,
                    cjkCharCount = candidate.cjkCharCount,
                    estimatedDurationSec = candidate.estimatedDurationSec,
                    tags = candidate.tags.joinToString(","),
                    qualityScore = candidate.qualityScore,
                    sourcePackage = sourcePackage,
                    sourceAppName = sourceAppName,
                    occurrenceCount = 1,
                    createdAt = timestamp,
                    lastSeenAt = timestamp
                )
            )
            if (rowId != -1L) {
                added++
            } else {
                dedup++
            }
        }
        return CorpusImportReport(addedCount = added, deduplicatedCount = dedup)
    }

    private companion object {
        val SKIPPED_OBSERVATION_STATUSES = setOf(
            "REDACTED",
            "STRUCTURE_ONLY",
            "MEDIA_ONLY",
            "EMPTY"
        )
    }
}
