package dev.ian.noticlaw.ui.corpus

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.corpus.CorpusConfig
import dev.ian.noticlaw.corpus.CorpusExportSummary
import dev.ian.noticlaw.corpus.CorpusImportReport
import dev.ian.noticlaw.corpus.CorpusOrganizeReport
import dev.ian.noticlaw.corpus.VocalLabMergeReport
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusCollectionScope
import dev.ian.noticlaw.domain.corpus.CorpusDifficulty
import dev.ian.noticlaw.domain.corpus.CorpusExportFormat
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusPlanSummary
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabExportPlan
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CorpusUiEvent {
    data class HistoryImported(val report: CorpusImportReport) : CorpusUiEvent
    data class ManualImported(val report: CorpusImportReport) : CorpusUiEvent
    data class VocalLabJsonMerged(val report: VocalLabMergeReport) : CorpusUiEvent
    data object VocalLabJsonInvalid : CorpusUiEvent
    data class Synthesized(val count: Int) : CorpusUiEvent
    data class SynthesisFailed(val reason: String) : CorpusUiEvent
    data object NoItemsNeedSynthesis : CorpusUiEvent
    data object ModelUnavailable : CorpusUiEvent
    data class PromptCopied(val count: Int) : CorpusUiEvent
    data class Organized(val report: CorpusOrganizeReport) : CorpusUiEvent
    data class Exported(val summary: CorpusExportSummary) : CorpusUiEvent
    data class ExportFailed(val reason: String) : CorpusUiEvent
    data class PurgedExcluded(val count: Int) : CorpusUiEvent
    data object EditDuplicateOrInvalid : CorpusUiEvent
}

enum class CorpusReadinessFilter {
    ALL_ACTIVE,
    VOCALLAB_READY,
    NEEDS_ENGLISH,
    EXCLUDED
}

data class CorpusFilterState(
    val readiness: CorpusReadinessFilter = CorpusReadinessFilter.ALL_ACTIVE,
    val category: CorpusCategory? = null,
    val difficulty: CorpusDifficulty? = null,
    val query: String = ""
)

data class CorpusUiState(
    val allItems: List<CorpusItem> = emptyList(),
    val filteredItems: List<CorpusItem> = emptyList(),
    val summary: CorpusPlanSummary = ChineseCorpusProcessor.summarize(emptyList()),
    val config: CorpusConfig = CorpusConfig(),
    val filter: CorpusFilterState = CorpusFilterState(),
    val isModelAvailable: Boolean = false,
    val isBusy: Boolean = false,
    val synthesizingItemId: Long? = null
)

class CorpusViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val repository = app.corpusRepository
    private val configStore = app.corpusConfigStore
    private val exporter = app.corpusExporter
    private val synthesizer = app.corpusSynthesizer

    private val filterState = MutableStateFlow(CorpusFilterState())
    private val busyState = MutableStateFlow(false)
    private val synthesizingItemState = MutableStateFlow<Long?>(null)

    private val _event = MutableStateFlow<CorpusUiEvent?>(null)
    val event: StateFlow<CorpusUiEvent?> = _event.asStateFlow()

    val uiState: StateFlow<CorpusUiState> = combine(
        repository.observeAllItems(),
        configStore.config,
        filterState,
        busyState,
        synthesizingItemState
    ) { items, config, filter, busy, synthId ->
        val summary = ChineseCorpusProcessor.summarize(items)
        val trimmedQuery = filter.query.trim().lowercase()
        val filtered = items.filter { item ->
            val readinessMatches = when (filter.readiness) {
                CorpusReadinessFilter.ALL_ACTIVE -> item.status != CorpusStatus.EXCLUDED
                CorpusReadinessFilter.VOCALLAB_READY -> item.isVocalLabReady
                CorpusReadinessFilter.NEEDS_ENGLISH ->
                    item.status != CorpusStatus.EXCLUDED && item.englishText.isNullOrBlank()
                CorpusReadinessFilter.EXCLUDED -> item.status == CorpusStatus.EXCLUDED
            }
            val categoryMatches = filter.category == null || item.category == filter.category
            val difficultyMatches = filter.difficulty == null || item.difficulty == filter.difficulty
            val queryMatches = trimmedQuery.isEmpty() ||
                item.text.lowercase().contains(trimmedQuery) ||
                item.titleZh.lowercase().contains(trimmedQuery) ||
                item.englishText?.lowercase()?.contains(trimmedQuery) == true ||
                item.tags.any { it.lowercase().contains(trimmedQuery) }
            readinessMatches && categoryMatches && difficultyMatches && queryMatches
        }
        CorpusUiState(
            allItems = items,
            filteredItems = filtered,
            summary = summary,
            config = config,
            filter = filter,
            isModelAvailable = synthesizer.isModelAvailable,
            isBusy = busy,
            synthesizingItemId = synthId
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = CorpusUiState(
            config = configStore.config.value,
            isModelAvailable = synthesizer.isModelAvailable
        )
    )

    fun setReadinessFilter(readiness: CorpusReadinessFilter) {
        filterState.value = filterState.value.copy(readiness = readiness)
    }

    fun setCategoryFilter(category: CorpusCategory?) {
        filterState.value = filterState.value.copy(category = category)
    }

    fun setSearchQuery(query: String) {
        filterState.value = filterState.value.copy(query = query)
    }

    fun updateConfig(transform: (CorpusConfig) -> CorpusConfig) {
        configStore.update(transform)
    }

    fun setCollectionEnabled(enabled: Boolean) {
        configStore.update { it.copy(collectionEnabled = enabled) }
    }

    fun setCollectionScope(scope: CorpusCollectionScope) {
        configStore.update { it.copy(scope = scope) }
    }

    fun importFromHistory() {
        if (busyState.value) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val report = repository.importFromCapturedHistory()
                _event.value = CorpusUiEvent.HistoryImported(report)
            } finally {
                busyState.value = false
            }
        }
    }

    fun importManualText(rawText: String) {
        if (rawText.isBlank()) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val report = repository.importManualText(rawText)
                _event.value = CorpusUiEvent.ManualImported(report)
            } finally {
                busyState.value = false
            }
        }
    }

    fun importVocalLabJson(rawJson: String) {
        if (rawJson.isBlank()) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val report = repository.mergeVocalLabJson(rawJson)
                if (report.updatedCount == 0 && report.addedCount == 0) {
                    _event.value = CorpusUiEvent.VocalLabJsonInvalid
                } else {
                    _event.value = CorpusUiEvent.VocalLabJsonMerged(report)
                }
            } catch (_: Exception) {
                _event.value = CorpusUiEvent.VocalLabJsonInvalid
            } finally {
                busyState.value = false
            }
        }
    }

    fun importVocalLabJsonFromUri(uri: Uri) {
        if (busyState.value) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val raw = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    }.orEmpty()
                }
                val report = repository.mergeVocalLabJson(raw)
                if (report.updatedCount == 0 && report.addedCount == 0) {
                    _event.value = CorpusUiEvent.VocalLabJsonInvalid
                } else {
                    _event.value = CorpusUiEvent.VocalLabJsonMerged(report)
                }
            } catch (_: Exception) {
                _event.value = CorpusUiEvent.VocalLabJsonInvalid
            } finally {
                busyState.value = false
            }
        }
    }

    fun synthesizePendingWithModel(maxItems: Int = 5) {
        if (busyState.value) return
        if (!synthesizer.isModelAvailable) {
            _event.value = CorpusUiEvent.ModelUnavailable
            return
        }
        val targets = uiState.value.allItems
            .filter { it.status != CorpusStatus.EXCLUDED && it.englishText.isNullOrBlank() }
            .take(maxItems)
        if (targets.isEmpty()) {
            _event.value = CorpusUiEvent.NoItemsNeedSynthesis
            return
        }
        viewModelScope.launch {
            busyState.value = true
            try {
                var converted = 0
                for (item in targets) {
                    synthesizingItemState.value = item.id
                    val generated = synthesizer.synthesizeBatch(listOf(item.text))
                    val phrase = generated.firstOrNull()
                    if (phrase != null && repository.applyVocalLabPhraseToItem(item.id, phrase)) {
                        converted++
                    }
                }
                _event.value = CorpusUiEvent.Synthesized(converted)
            } catch (error: Exception) {
                _event.value = CorpusUiEvent.SynthesisFailed(
                    error.message ?: error.javaClass.simpleName
                )
            } finally {
                synthesizingItemState.value = null
                busyState.value = false
            }
        }
    }

    fun synthesizeSingleItem(item: CorpusItem) {
        if (busyState.value) return
        if (!synthesizer.isModelAvailable) {
            _event.value = CorpusUiEvent.ModelUnavailable
            return
        }
        viewModelScope.launch {
            busyState.value = true
            synthesizingItemState.value = item.id
            try {
                val generated = synthesizer.synthesizeBatch(listOf(item.text))
                val phrase = generated.firstOrNull()
                if (phrase != null && repository.applyVocalLabPhraseToItem(item.id, phrase)) {
                    _event.value = CorpusUiEvent.Synthesized(1)
                } else {
                    _event.value = CorpusUiEvent.SynthesisFailed("Empty or invalid model JSON")
                }
            } catch (error: Exception) {
                _event.value = CorpusUiEvent.SynthesisFailed(
                    error.message ?: error.javaClass.simpleName
                )
            } finally {
                synthesizingItemState.value = null
                busyState.value = false
            }
        }
    }

    fun buildPromptForUntranslated(maxItems: Int = 20): Pair<String, Int>? {
        val pending = uiState.value.allItems
            .filter { it.status != CorpusStatus.EXCLUDED && it.englishText.isNullOrBlank() }
            .take(maxItems)
        val targets = pending.ifEmpty {
            uiState.value.allItems
                .filter { it.status != CorpusStatus.EXCLUDED }
                .take(maxItems)
        }
        if (targets.isEmpty()) return null
        val prompt = VocalLabExportFormatter.buildConversionPrompt(targets.map { it.text })
        return prompt to targets.size
    }

    fun notifyPromptCopied(count: Int) {
        _event.value = CorpusUiEvent.PromptCopied(count)
    }

    fun autoOrganize() {
        if (busyState.value) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val report = repository.autoOrganizeLocalCorpus()
                _event.value = CorpusUiEvent.Organized(report)
            } finally {
                busyState.value = false
            }
        }
    }

    fun setItemStatus(id: Long, status: CorpusStatus) {
        viewModelScope.launch {
            repository.updateStatus(id, status)
        }
    }

    fun editVocalLabItem(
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
    ) {
        viewModelScope.launch {
            val saved = repository.updateVocalLabItem(
                id = id,
                titleZh = titleZh,
                chineseMeaning = chineseMeaning,
                englishText = englishText,
                level = level,
                ipaUs = ipaUs,
                ipaUk = ipaUk,
                focusHintZh = focusHintZh,
                chunks = chunks,
                category = category
            )
            if (!saved) {
                _event.value = CorpusUiEvent.EditDuplicateOrInvalid
            }
        }
    }

    fun deleteItem(id: Long) {
        viewModelScope.launch {
            repository.deleteItem(id)
        }
    }

    fun purgeExcluded() {
        viewModelScope.launch {
            val count = repository.purgeExcluded()
            _event.value = CorpusUiEvent.PurgedExcluded(count)
        }
    }

    fun suggestedExportFileName(format: CorpusExportFormat): String =
        exporter.suggestedFileName(format)

    fun buildExportPlanPreview(
        approvedOnly: Boolean,
        includeId: Boolean,
        includeLevel: Boolean
    ): VocalLabExportPlan {
        val candidates = uiState.value.allItems.filter { item ->
            if (approvedOnly) item.status == CorpusStatus.APPROVED
            else item.status != CorpusStatus.EXCLUDED
        }
        return VocalLabExportFormatter.buildVocalLabExportPlan(
            items = candidates,
            includeId = includeId,
            includeLevel = includeLevel
        )
    }

    fun previewExportSnippet(
        format: CorpusExportFormat,
        approvedOnly: Boolean,
        includeId: Boolean,
        includeLevel: Boolean
    ): String {
        val candidates = uiState.value.allItems.filter { item ->
            if (approvedOnly) item.status == CorpusStatus.APPROVED
            else item.status != CorpusStatus.EXCLUDED
        }
        if (candidates.isEmpty()) return ""
        return when (format) {
            CorpusExportFormat.VOCALLAB_JSON,
            CorpusExportFormat.VOCALLAB_BUNDLE_ZIP -> {
                val plan = VocalLabExportFormatter.buildVocalLabExportPlan(
                    items = candidates,
                    includeId = includeId,
                    includeLevel = includeLevel
                )
                VocalLabExportFormatter.formatVocalLabJson(plan.phrases.take(2))
            }
            CorpusExportFormat.CSV ->
                VocalLabExportFormatter.formatCsv(candidates.take(2))
            CorpusExportFormat.PLAIN_TEXT ->
                VocalLabExportFormatter.formatPlainText(candidates.take(4), groupedByCategory = false)
        }
    }

    fun exportCorpus(
        destination: Uri,
        format: CorpusExportFormat,
        approvedOnly: Boolean,
        includeId: Boolean,
        includeLevel: Boolean
    ) {
        if (busyState.value) return
        viewModelScope.launch {
            busyState.value = true
            try {
                val summary = exporter.export(
                    destination = destination,
                    format = format,
                    approvedOnly = approvedOnly,
                    includeId = includeId,
                    includeLevel = includeLevel
                )
                _event.value = CorpusUiEvent.Exported(summary)
            } catch (error: Exception) {
                _event.value = CorpusUiEvent.ExportFailed(
                    error.message ?: error.javaClass.simpleName
                )
            } finally {
                busyState.value = false
            }
        }
    }

    fun consumeEvent() {
        _event.value = null
    }
}
