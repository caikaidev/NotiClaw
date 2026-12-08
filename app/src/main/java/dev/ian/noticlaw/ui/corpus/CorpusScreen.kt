package dev.ian.noticlaw.ui.corpus

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusExportFormat
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusPlanSummary
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import dev.ian.noticlaw.ui.components.AnimatedCountText
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.theme.NotiClawMotion

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CorpusScreen(
    onBack: () -> Unit,
    viewModel: CorpusViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val event by viewModel.event.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var showExportDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showManualImportDialog by remember { mutableStateOf(false) }
    var manualImportJsonMode by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<CorpusItem?>(null) }

    var pendingExportFormat by remember { mutableStateOf(CorpusExportFormat.VOCALLAB_JSON) }
    var pendingApprovedOnly by remember { mutableStateOf(false) }
    var pendingIncludeId by remember { mutableStateOf(true) }
    var pendingIncludeLevel by remember { mutableStateOf(false) }

    fun handleDestination(uri: android.net.Uri?) {
        if (uri != null) {
            viewModel.exportCorpus(
                destination = uri,
                format = pendingExportFormat,
                approvedOnly = pendingApprovedOnly,
                includeId = pendingIncludeId,
                includeLevel = pendingIncludeLevel
            )
        }
    }

    val jsonExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CorpusExportFormat.VOCALLAB_JSON.mimeType),
        ::handleDestination
    )
    val zipExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CorpusExportFormat.VOCALLAB_BUNDLE_ZIP.mimeType),
        ::handleDestination
    )
    val csvExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CorpusExportFormat.CSV.mimeType),
        ::handleDestination
    )
    val txtExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(CorpusExportFormat.PLAIN_TEXT.mimeType),
        ::handleDestination
    )
    val jsonImportFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importVocalLabJsonFromUri(uri)
        }
    }

    val eventMessage = when (val e = event) {
        null -> null
        is CorpusUiEvent.HistoryImported -> stringResource(
            R.string.corpus_event_history_imported,
            e.report.addedCount,
            e.report.deduplicatedCount
        )
        is CorpusUiEvent.ManualImported -> stringResource(
            R.string.corpus_event_manual_imported,
            e.report.addedCount
        )
        is CorpusUiEvent.VocalLabJsonMerged -> stringResource(
            R.string.corpus_event_json_merged,
            e.report.updatedCount,
            e.report.addedCount
        )
        CorpusUiEvent.VocalLabJsonInvalid -> stringResource(R.string.corpus_event_json_invalid)
        is CorpusUiEvent.Synthesized -> stringResource(
            R.string.corpus_event_synthesized,
            e.count
        )
        is CorpusUiEvent.SynthesisFailed -> stringResource(
            R.string.corpus_event_synthesis_failed,
            e.reason
        )
        CorpusUiEvent.NoItemsNeedSynthesis -> stringResource(R.string.corpus_event_none_need_synthesis)
        CorpusUiEvent.ModelUnavailable -> stringResource(R.string.corpus_event_model_unavailable)
        is CorpusUiEvent.PromptCopied -> stringResource(
            R.string.corpus_event_prompt_copied,
            e.count
        )
        is CorpusUiEvent.Organized -> stringResource(
            R.string.corpus_event_organized,
            e.report.promotedToApproved,
            e.report.deduplicatedRemoved,
            e.report.excludedLowQuality
        )
        is CorpusUiEvent.Exported -> stringResource(
            R.string.corpus_event_exported,
            e.summary.itemCount
        )
        is CorpusUiEvent.ExportFailed -> stringResource(
            R.string.corpus_event_export_failed,
            e.reason
        )
        is CorpusUiEvent.PurgedExcluded -> stringResource(
            R.string.corpus_event_purged_excluded,
            e.count
        )
        CorpusUiEvent.EditDuplicateOrInvalid -> stringResource(R.string.corpus_event_edit_invalid)
    }

    LaunchedEffect(eventMessage) {
        if (eventMessage != null) {
            snackbarHostState.showSnackbar(eventMessage)
            viewModel.consumeEvent()
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            MediumTopAppBar(
                title = { Text(stringResource(R.string.corpus_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("corpus_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.testTag("corpus_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.corpus_settings_title)
                        )
                    }
                    IconButton(
                        onClick = { showExportDialog = true },
                        enabled = uiState.summary.approvedItems + uiState.summary.pendingItems > 0 && !uiState.isBusy,
                        modifier = Modifier.testTag("corpus_export_button")
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_corpus_export),
                            contentDescription = stringResource(R.string.corpus_export_action)
                        )
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    manualImportJsonMode = false
                    showManualImportDialog = true
                },
                modifier = Modifier.testTag("corpus_add_fab")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = stringResource(R.string.corpus_manual_import_title)
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxSize()
            ) {
                ExpandableSection(visible = uiState.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 88.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                item(key = "overview") {
                    CorpusOverviewCard(
                        summary = uiState.summary,
                        collectionEnabled = uiState.config.collectionEnabled,
                        isModelAvailable = uiState.isModelAvailable,
                        isBusy = uiState.isBusy,
                        onToggleCollection = viewModel::setCollectionEnabled,
                        onImportHistory = viewModel::importFromHistory,
                        onSynthesizeBatch = { viewModel.synthesizePendingWithModel() },
                        onCopyAiPrompt = {
                            val result = viewModel.buildPromptForUntranslated()
                            if (result != null) {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText("VocalLab AI Prompt", result.first)
                                )
                                viewModel.notifyPromptCopied(result.second)
                            }
                        },
                        onOpenJsonImport = {
                            manualImportJsonMode = true
                            showManualImportDialog = true
                        },
                        onAutoOrganize = viewModel::autoOrganize,
                        onOpenExport = { showExportDialog = true }
                    )
                }

                item(key = "filters") {
                    CorpusFilterBar(
                        filter = uiState.filter,
                        summary = uiState.summary,
                        onQueryChange = viewModel::setSearchQuery,
                        onReadinessSelect = viewModel::setReadinessFilter,
                        onCategorySelect = viewModel::setCategoryFilter
                    )
                }

                if (uiState.filteredItems.isEmpty()) {
                    item(key = "empty") {
                        CorpusEmptyState(
                            hasAnyItems = uiState.allItems.isNotEmpty(),
                            onImportHistory = viewModel::importFromHistory,
                            onManualImport = {
                                manualImportJsonMode = false
                                showManualImportDialog = true
                            }
                        )
                    }
                } else {
                    items(uiState.filteredItems, key = { it.id }) { item ->
                        CorpusItemCard(
                            item = item,
                            isSynthesizing = uiState.synthesizingItemId == item.id,
                            isBusy = uiState.isBusy,
                            onSynthesize = { viewModel.synthesizeSingleItem(item) },
                            onExclude = { viewModel.setItemStatus(item.id, CorpusStatus.EXCLUDED) },
                            onRestore = { viewModel.setItemStatus(item.id, CorpusStatus.PENDING) },
                            onEdit = { editingItem = item },
                            onDelete = { viewModel.deleteItem(item.id) },
                            modifier = Modifier.animateItem(
                                fadeInSpec = NotiClawMotion.effectsDefault(),
                                fadeOutSpec = NotiClawMotion.effectsFast(),
                                placementSpec = NotiClawMotion.spatialDefault()
                            )
                        )
                    }
                }
                }
            }
        }
    }

    if (showExportDialog) {
        CorpusExportDialog(
            approvedCount = uiState.summary.approvedItems,
            activeCount = uiState.summary.approvedItems + uiState.summary.pendingItems,
            planProvider = viewModel::buildExportPlanPreview,
            previewProvider = viewModel::previewExportSnippet,
            onDismiss = { showExportDialog = false },
            onConfirmExport = { format, approvedOnly, includeId, includeLevel ->
                showExportDialog = false
                pendingExportFormat = format
                pendingApprovedOnly = approvedOnly
                pendingIncludeId = includeId
                pendingIncludeLevel = includeLevel
                val fileName = viewModel.suggestedExportFileName(format)
                when (format) {
                    CorpusExportFormat.VOCALLAB_JSON -> jsonExportLauncher.launch(fileName)
                    CorpusExportFormat.VOCALLAB_BUNDLE_ZIP -> zipExportLauncher.launch(fileName)
                    CorpusExportFormat.CSV -> csvExportLauncher.launch(fileName)
                    CorpusExportFormat.PLAIN_TEXT -> txtExportLauncher.launch(fileName)
                }
            }
        )
    }

    if (showSettingsDialog) {
        CorpusSettingsDialog(
            config = uiState.config,
            excludedCount = uiState.summary.excludedItems,
            onUpdateConfig = viewModel::updateConfig,
            onPurgeExcluded = {
                viewModel.purgeExcluded()
                showSettingsDialog = false
            },
            onDismiss = { showSettingsDialog = false }
        )
    }

    if (showManualImportDialog) {
        CorpusManualImportDialog(
            config = uiState.config,
            initialJsonMode = manualImportJsonMode,
            onDismiss = { showManualImportDialog = false },
            onImportChineseText = { rawText ->
                showManualImportDialog = false
                viewModel.importManualText(rawText)
            },
            onImportVocalLabJson = { rawJson ->
                showManualImportDialog = false
                viewModel.importVocalLabJson(rawJson)
            },
            onPickJsonFile = {
                showManualImportDialog = false
                jsonImportFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            }
        )
    }

    editingItem?.let { item ->
        CorpusEditDialog(
            item = item,
            onDismiss = { editingItem = null },
            onSave = { titleZh, chineseMeaning, englishText, level, ipaUs, ipaUk, focusHintZh, chunks, category ->
                editingItem = null
                viewModel.editVocalLabItem(
                    id = item.id,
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
            }
        )
    }
}

@Composable
private fun CorpusOverviewCard(
    summary: CorpusPlanSummary,
    collectionEnabled: Boolean,
    isModelAvailable: Boolean,
    isBusy: Boolean,
    onToggleCollection: (Boolean) -> Unit,
    onImportHistory: () -> Unit,
    onSynthesizeBatch: () -> Unit,
    onCopyAiPrompt: () -> Unit,
    onOpenJsonImport: () -> Unit,
    onAutoOrganize: () -> Unit,
    onOpenExport: () -> Unit
) {
    val activeCount = summary.approvedItems + summary.pendingItems
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.corpus_banner_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(
                            if (collectionEnabled) {
                                R.string.corpus_collecting_on_hint
                            } else {
                                R.string.corpus_collecting_off_hint
                            }
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
                Switch(
                    checked = collectionEnabled,
                    onCheckedChange = onToggleCollection,
                    modifier = Modifier.testTag("corpus_collect_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricBox(
                    modifier = Modifier.weight(1f),
                    value = summary.vocalLabReadyItems,
                    label = stringResource(R.string.corpus_metric_vocallab_ready)
                )
                MetricBox(
                    modifier = Modifier.weight(1f),
                    value = summary.needsEnglishItems,
                    label = stringResource(R.string.corpus_metric_needs_english)
                )
                MetricBox(
                    modifier = Modifier.weight(1f),
                    value = summary.totalCjkChars,
                    label = stringResource(R.string.corpus_metric_chars)
                )
            }

            if (activeCount > 0) {
                CategoryDistributionBar(categoryCounts = summary.categoryCounts)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onImportHistory,
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("corpus_import_history_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.corpus_import_history_short),
                        modifier = Modifier.padding(start = 6.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalButton(
                    onClick = if (isModelAvailable) onSynthesizeBatch else onAutoOrganize,
                    enabled = !isBusy && activeCount > 0,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("corpus_synthesize_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(R.drawable.ic_corpus_spark),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(
                            if (isModelAvailable) {
                                R.string.corpus_synthesize_with_model
                            } else {
                                R.string.corpus_organize_short
                            }
                        ),
                        modifier = Modifier.padding(start = 6.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyAiPrompt,
                    enabled = !isBusy && activeCount > 0,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("corpus_copy_prompt_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.corpus_copy_ai_prompt),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = onOpenJsonImport,
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("corpus_import_json_button"),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.corpus_import_json_short),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Button(
                onClick = onOpenExport,
                enabled = !isBusy && activeCount > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("corpus_export_vocallab_button")
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_corpus_export),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.corpus_export_vocallab_cta),
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun MetricBox(
    modifier: Modifier = Modifier,
    value: Int,
    label: String
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
        contentColor = MaterialTheme.colorScheme.onSurface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            AnimatedCountText(
                count = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            HintText(text = label)
        }
    }
}

@Composable
private fun CategoryDistributionBar(categoryCounts: Map<CorpusCategory, Int>) {
    val total = categoryCounts.values.sum()
    if (total <= 0) return
    val colors = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.onPrimaryContainer,
        MaterialTheme.colorScheme.inversePrimary,
        MaterialTheme.colorScheme.outline
    )
    val ordered = CorpusCategory.entries.mapNotNull { cat ->
        val count = categoryCounts[cat] ?: 0
        if (count > 0) cat to count else null
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        ) {
            val gapPx = 3.dp.toPx()
            val availableWidth = (size.width - gapPx * (ordered.size - 1)).coerceAtLeast(0f)
            var currentX = 0f
            ordered.forEachIndexed { index, (cat, count) ->
                val segWidth = (availableWidth * (count.toFloat() / total.toFloat())).coerceAtLeast(4.dp.toPx())
                drawRoundRect(
                    color = colors[cat.ordinal % colors.size],
                    topLeft = Offset(currentX, 0f),
                    size = Size(segWidth, size.height),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
                currentX += segWidth + if (index < ordered.lastIndex) gapPx else 0f
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ordered.forEach { (cat, count) ->
                Text(
                    text = "${stringResource(categoryLabelRes(cat))} $count",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun CorpusFilterBar(
    filter: CorpusFilterState,
    summary: CorpusPlanSummary,
    onQueryChange: (String) -> Unit,
    onReadinessSelect: (CorpusReadinessFilter) -> Unit,
    onCategorySelect: (CorpusCategory?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = filter.query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("corpus_search_input"),
            singleLine = true,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (filter.query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.corpus_clear_search)
                        )
                    }
                }
            },
            placeholder = { Text(stringResource(R.string.corpus_search_placeholder)) }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = filter.readiness == CorpusReadinessFilter.ALL_ACTIVE,
                onClick = { onReadinessSelect(CorpusReadinessFilter.ALL_ACTIVE) },
                label = {
                    Text(
                        stringResource(
                            R.string.corpus_filter_active,
                            summary.approvedItems + summary.pendingItems
                        )
                    )
                }
            )
            FilterChip(
                selected = filter.readiness == CorpusReadinessFilter.VOCALLAB_READY,
                onClick = { onReadinessSelect(CorpusReadinessFilter.VOCALLAB_READY) },
                label = {
                    Text(
                        stringResource(
                            R.string.corpus_filter_vocallab_ready,
                            summary.vocalLabReadyItems
                        )
                    )
                }
            )
            FilterChip(
                selected = filter.readiness == CorpusReadinessFilter.NEEDS_ENGLISH,
                onClick = { onReadinessSelect(CorpusReadinessFilter.NEEDS_ENGLISH) },
                label = {
                    Text(
                        stringResource(
                            R.string.corpus_filter_needs_english,
                            summary.needsEnglishItems
                        )
                    )
                }
            )
            FilterChip(
                selected = filter.readiness == CorpusReadinessFilter.EXCLUDED,
                onClick = { onReadinessSelect(CorpusReadinessFilter.EXCLUDED) },
                label = {
                    Text(
                        stringResource(
                            R.string.corpus_filter_excluded,
                            summary.excludedItems
                        )
                    )
                }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = filter.category == null,
                onClick = { onCategorySelect(null) },
                label = { Text(stringResource(R.string.corpus_filter_all_categories)) }
            )
            CorpusCategory.entries.forEach { category ->
                val count = summary.categoryCounts[category] ?: 0
                if (count > 0 || filter.category == category) {
                    FilterChip(
                        selected = filter.category == category,
                        onClick = {
                            onCategorySelect(if (filter.category == category) null else category)
                        },
                        label = { Text("${stringResource(categoryLabelRes(category))} ($count)") }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CorpusItemCard(
    item: CorpusItem,
    isSynthesizing: Boolean,
    isBusy: Boolean,
    onSynthesize: () -> Unit,
    onExclude: () -> Unit,
    onRestore: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("corpus_item_card_${item.id}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = item.titleZh,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.isVocalLabReady) {
                    Tag(
                        text = stringResource(R.string.corpus_badge_vocallab_ready),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                } else if (item.status == CorpusStatus.EXCLUDED) {
                    Tag(
                        text = stringResource(R.string.corpus_status_excluded),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Tag(
                        text = stringResource(R.string.corpus_badge_needs_english),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }

            item.englishText?.let { english ->
                Text(
                    text = english,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            item.ipaUs?.let { ipa ->
                Text(
                    text = ipa,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = item.text,
                style = if (item.englishText != null) {
                    MaterialTheme.typography.bodyMedium
                } else {
                    MaterialTheme.typography.bodyLarge
                },
                color = if (item.englishText != null) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )

            item.focusHintZh?.let { hint ->
                HintText(
                    text = stringResource(R.string.corpus_focus_hint_prefix, hint),
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            if (item.chunks.size >= 2) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item.chunks.forEach { chunk ->
                        Tag(
                            text = chunk,
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Tag(
                    text = stringResource(categoryLabelRes(item.category)),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (item.vocalLabLevel != VocalLabLevel.IMPORTED) {
                    Tag(
                        text = stringResource(vocalLabLevelLabelRes(item.vocalLabLevel)),
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                Tag(
                    text = stringResource(difficultyLabelRes(item.difficulty)),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                HintText(
                    text = buildString {
                        append(stringResource(R.string.corpus_char_count_label, item.cjkCharCount))
                        if (item.occurrenceCount > 1) {
                            append(" · ×${item.occurrenceCount}")
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isSynthesizing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else if (item.status != CorpusStatus.EXCLUDED) {
                        IconButton(
                            onClick = onSynthesize,
                            enabled = !isBusy
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_corpus_spark),
                                contentDescription = stringResource(R.string.corpus_action_synthesize),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(onClick = onEdit) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = stringResource(R.string.corpus_action_edit),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (item.status == CorpusStatus.EXCLUDED) {
                        IconButton(onClick = onRestore) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.corpus_action_restore),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        IconButton(onClick = onExclude) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.corpus_action_exclude),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.corpus_action_delete),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CorpusEmptyState(
    hasAnyItems: Boolean,
    onImportHistory: () -> Unit,
    onManualImport: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            Icon(
                imageVector = ImageVector.vectorResource(R.drawable.ic_corpus_book),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.outline
            )
            Text(
                text = stringResource(
                    if (hasAnyItems) R.string.corpus_empty_filter_title else R.string.corpus_empty_title
                ),
                style = MaterialTheme.typography.titleMedium
            )
            HintText(
                text = stringResource(
                    if (hasAnyItems) R.string.corpus_empty_filter_desc else R.string.corpus_empty_desc
                )
            )
            if (!hasAnyItems) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = onImportHistory) {
                        Text(stringResource(R.string.corpus_import_history_short))
                    }
                    OutlinedButton(onClick = onManualImport) {
                        Text(stringResource(R.string.corpus_manual_import_short))
                    }
                }
            }
        }
    }
}
