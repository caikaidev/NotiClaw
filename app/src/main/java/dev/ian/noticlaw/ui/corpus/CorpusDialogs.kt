package dev.ian.noticlaw.ui.corpus

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.corpus.CorpusConfig
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.corpus.CorpusCategory
import dev.ian.noticlaw.domain.corpus.CorpusCollectionScope
import dev.ian.noticlaw.domain.corpus.CorpusDifficulty
import dev.ian.noticlaw.domain.corpus.CorpusExportFormat
import dev.ian.noticlaw.domain.corpus.CorpusItem
import dev.ian.noticlaw.domain.corpus.CorpusStatus
import dev.ian.noticlaw.domain.corpus.CorpusStyle
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabExportPlan
import dev.ian.noticlaw.domain.corpus.VocalLabLevel
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SwitchRow

@StringRes
fun categoryLabelRes(category: CorpusCategory): Int = when (category) {
    CorpusCategory.DAILY_CHAT -> R.string.corpus_cat_daily_chat
    CorpusCategory.WORK_OFFICE -> R.string.corpus_cat_work_office
    CorpusCategory.NEWS_INFO -> R.string.corpus_cat_news_info
    CorpusCategory.LIFE_SERVICE -> R.string.corpus_cat_life_service
    CorpusCategory.TECH_LEARNING -> R.string.corpus_cat_tech_learning
    CorpusCategory.OTHER -> R.string.corpus_cat_other
}

@StringRes
fun vocalLabLevelLabelRes(level: VocalLabLevel): Int = when (level) {
    VocalLabLevel.IMPORTED -> R.string.corpus_level_imported
    VocalLabLevel.DAILY -> R.string.corpus_level_daily
    VocalLabLevel.WORK -> R.string.corpus_level_work
    VocalLabLevel.IELTS -> R.string.corpus_level_ielts
    VocalLabLevel.ANCHOR -> R.string.corpus_level_anchor
}

@StringRes
fun difficultyLabelRes(difficulty: CorpusDifficulty): Int = when (difficulty) {
    CorpusDifficulty.SHORT -> R.string.corpus_diff_short
    CorpusDifficulty.MEDIUM -> R.string.corpus_diff_medium
    CorpusDifficulty.LONG -> R.string.corpus_diff_long
}

@StringRes
fun styleLabelRes(style: CorpusStyle): Int = when (style) {
    CorpusStyle.STATEMENT -> R.string.corpus_style_statement
    CorpusStyle.QUESTION -> R.string.corpus_style_question
    CorpusStyle.EXCLAMATION -> R.string.corpus_style_exclamation
    CorpusStyle.DIALOGUE -> R.string.corpus_style_dialogue
}

@StringRes
fun statusLabelRes(status: CorpusStatus): Int = when (status) {
    CorpusStatus.APPROVED -> R.string.corpus_status_approved
    CorpusStatus.PENDING -> R.string.corpus_status_pending
    CorpusStatus.EXCLUDED -> R.string.corpus_status_excluded
}

@StringRes
fun exportFormatLabelRes(format: CorpusExportFormat): Int = when (format) {
    CorpusExportFormat.VOCALLAB_JSON -> R.string.corpus_export_fmt_json
    CorpusExportFormat.VOCALLAB_BUNDLE_ZIP -> R.string.corpus_export_fmt_zip
    CorpusExportFormat.CSV -> R.string.corpus_export_fmt_csv
    CorpusExportFormat.PLAIN_TEXT -> R.string.corpus_export_fmt_txt
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CorpusExportDialog(
    approvedCount: Int,
    activeCount: Int,
    planProvider: (Boolean, Boolean, Boolean) -> VocalLabExportPlan,
    previewProvider: (CorpusExportFormat, Boolean, Boolean, Boolean) -> String,
    onDismiss: () -> Unit,
    onConfirmExport: (CorpusExportFormat, Boolean, Boolean, Boolean) -> Unit
) {
    var selectedFormat by remember { mutableStateOf(CorpusExportFormat.VOCALLAB_JSON) }
    var approvedOnly by remember { mutableStateOf(false) }
    var includeId by remember { mutableStateOf(true) }
    var includeLevel by remember { mutableStateOf(false) }

    val plan = remember(approvedOnly, includeId, includeLevel, approvedCount, activeCount) {
        planProvider(approvedOnly, includeId, includeLevel)
    }
    val exportCount = if (selectedFormat == CorpusExportFormat.VOCALLAB_JSON) {
        plan.phrases.size
    } else {
        if (approvedOnly) approvedCount else activeCount
    }
    val preview = remember(selectedFormat, approvedOnly, includeId, includeLevel, approvedCount, activeCount) {
        previewProvider(selectedFormat, approvedOnly, includeId, includeLevel)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.corpus_export_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HintText(stringResource(R.string.corpus_export_dialog_desc))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CorpusExportFormat.entries.forEach { format ->
                        FilterChip(
                            selected = selectedFormat == format,
                            onClick = { selectedFormat = format },
                            label = { Text(stringResource(exportFormatLabelRes(format))) },
                            modifier = Modifier.testTag("export_format_${format.extension}")
                        )
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(
                                R.string.corpus_export_vocallab_preflight,
                                plan.phrases.size,
                                plan.missingEnglishCount,
                                plan.duplicateEnglishCount
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        if (selectedFormat == CorpusExportFormat.VOCALLAB_JSON && plan.phrases.isEmpty()) {
                            Text(
                                text = stringResource(R.string.corpus_export_need_english_tip),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                SwitchRow(
                    title = stringResource(R.string.corpus_export_approved_only),
                    description = stringResource(
                        R.string.corpus_export_count_hint,
                        exportCount
                    ),
                    checked = approvedOnly,
                    onCheckedChange = { approvedOnly = it }
                )

                SwitchRow(
                    title = stringResource(R.string.corpus_export_include_id),
                    description = stringResource(R.string.corpus_export_include_id_desc),
                    checked = includeId,
                    onCheckedChange = { includeId = it }
                )

                SwitchRow(
                    title = stringResource(R.string.corpus_export_include_level),
                    description = stringResource(R.string.corpus_export_include_level_desc),
                    checked = includeLevel,
                    onCheckedChange = { includeLevel = it }
                )

                if (preview.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.corpus_export_preview_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Text(
                            text = preview.take(900),
                            modifier = Modifier
                                .padding(10.dp)
                                .verticalScroll(rememberScrollState())
                                .horizontalScroll(rememberScrollState()),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirmExport(selectedFormat, approvedOnly, includeId, includeLevel) },
                enabled = exportCount > 0,
                modifier = Modifier.testTag("confirm_corpus_export_button")
            ) {
                Text(stringResource(R.string.corpus_export_confirm, exportCount))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@Composable
fun CorpusSettingsDialog(
    config: CorpusConfig,
    excludedCount: Int,
    onUpdateConfig: ((CorpusConfig) -> CorpusConfig) -> Unit,
    onPurgeExcluded: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.corpus_settings_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SwitchRow(
                    title = stringResource(R.string.corpus_setting_enable),
                    description = stringResource(R.string.corpus_setting_enable_desc),
                    checked = config.collectionEnabled,
                    onCheckedChange = { enabled ->
                        onUpdateConfig { it.copy(collectionEnabled = enabled) }
                    }
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.corpus_setting_scope_title),
                        style = MaterialTheme.typography.labelLarge
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = config.scope == CorpusCollectionScope.ALL_APPS,
                            onClick = {
                                onUpdateConfig { it.copy(scope = CorpusCollectionScope.ALL_APPS) }
                            },
                            label = { Text(stringResource(R.string.corpus_scope_all_apps)) }
                        )
                        FilterChip(
                            selected = config.scope == CorpusCollectionScope.MONITORED_ONLY,
                            onClick = {
                                onUpdateConfig { it.copy(scope = CorpusCollectionScope.MONITORED_ONLY) }
                            },
                            label = { Text(stringResource(R.string.corpus_scope_monitored_only)) }
                        )
                    }
                }

                HorizontalDivider()

                SwitchRow(
                    title = stringResource(R.string.corpus_setting_redact),
                    description = stringResource(R.string.corpus_setting_redact_desc),
                    checked = config.redactSensitiveData,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(redactSensitiveData = checked) }
                    }
                )

                SwitchRow(
                    title = stringResource(R.string.corpus_setting_skip_otp),
                    description = stringResource(R.string.corpus_setting_skip_otp_desc),
                    checked = config.skipVerificationCodes,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(skipVerificationCodes = checked) }
                    }
                )

                SwitchRow(
                    title = stringResource(R.string.corpus_setting_strip_emoji),
                    description = stringResource(R.string.corpus_setting_strip_emoji_desc),
                    checked = config.stripEmoji,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(stripEmoji = checked) }
                    }
                )

                SwitchRow(
                    title = stringResource(R.string.corpus_setting_auto_approve),
                    description = stringResource(R.string.corpus_setting_auto_approve_desc),
                    checked = config.autoApproveHighQuality,
                    onCheckedChange = { checked ->
                        onUpdateConfig { it.copy(autoApproveHighQuality = checked) }
                    }
                )

                if (excludedCount > 0) {
                    HorizontalDivider()
                    OutlinedButton(
                        onClick = onPurgeExcluded,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("purge_excluded_button")
                    ) {
                        Text(stringResource(R.string.corpus_purge_excluded, excludedCount))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.done))
            }
        }
    )
}

@Composable
fun CorpusManualImportDialog(
    config: CorpusConfig,
    initialJsonMode: Boolean,
    onDismiss: () -> Unit,
    onImportChineseText: (String) -> Unit,
    onImportVocalLabJson: (String) -> Unit,
    onPickJsonFile: () -> Unit
) {
    var jsonMode by remember(initialJsonMode) { mutableStateOf(initialJsonMode) }
    var inputText by remember { mutableStateOf("") }

    val chinesePreviewCount = remember(inputText, config, jsonMode) {
        if (jsonMode || inputText.isBlank()) 0
        else ChineseCorpusProcessor.extractFromRawText(
            rawSegments = listOf(inputText),
            options = config.toExtractionOptions()
        ).size
    }
    val vocalLabPreviewCount = remember(inputText, jsonMode) {
        if (!jsonMode || inputText.isBlank()) 0
        else runCatching { VocalLabExportFormatter.parseVocalLabJson(inputText).size }.getOrDefault(0)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (jsonMode) R.string.corpus_import_json_title else R.string.corpus_manual_import_title
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !jsonMode,
                        onClick = { jsonMode = false },
                        label = { Text(stringResource(R.string.corpus_manual_mode_chinese)) }
                    )
                    FilterChip(
                        selected = jsonMode,
                        onClick = { jsonMode = true },
                        label = { Text(stringResource(R.string.corpus_manual_mode_json)) }
                    )
                }

                HintText(
                    stringResource(
                        if (jsonMode) R.string.corpus_import_json_desc else R.string.corpus_manual_import_desc
                    )
                )

                if (jsonMode) {
                    OutlinedButton(
                        onClick = onPickJsonFile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pick_vocallab_json_file_button")
                    ) {
                        Text(stringResource(R.string.corpus_pick_json_file))
                    }
                }

                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 220.dp)
                        .testTag("corpus_manual_input"),
                    placeholder = {
                        Text(
                            stringResource(
                                if (jsonMode) {
                                    R.string.corpus_import_json_hint
                                } else {
                                    R.string.corpus_manual_import_hint
                                }
                            )
                        )
                    }
                )

                HintText(
                    text = if (jsonMode) {
                        stringResource(R.string.corpus_json_preview_count, vocalLabPreviewCount)
                    } else {
                        stringResource(R.string.corpus_manual_preview_count, chinesePreviewCount)
                    },
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (jsonMode) {
                        onImportVocalLabJson(inputText)
                    } else {
                        onImportChineseText(inputText)
                    }
                },
                enabled = if (jsonMode) vocalLabPreviewCount > 0 else chinesePreviewCount > 0,
                modifier = Modifier.testTag("confirm_manual_import_button")
            ) {
                Text(
                    stringResource(
                        if (jsonMode) R.string.corpus_import_json_action else R.string.corpus_manual_import_action
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CorpusEditDialog(
    item: CorpusItem,
    onDismiss: () -> Unit,
    onSave: (
        titleZh: String,
        chineseMeaning: String,
        englishText: String?,
        level: VocalLabLevel,
        ipaUs: String?,
        ipaUk: String?,
        focusHintZh: String?,
        chunks: List<String>,
        category: CorpusCategory
    ) -> Unit
) {
    var titleZh by remember(item.id) { mutableStateOf(item.titleZh) }
    var chineseMeaning by remember(item.id) { mutableStateOf(item.text) }
    var englishText by remember(item.id) { mutableStateOf(item.englishText.orEmpty()) }
    var level by remember(item.id) { mutableStateOf(item.vocalLabLevel) }
    var ipaUs by remember(item.id) { mutableStateOf(item.ipaUs.orEmpty()) }
    var ipaUk by remember(item.id) { mutableStateOf(item.ipaUk.orEmpty()) }
    var focusHintZh by remember(item.id) { mutableStateOf(item.focusHintZh.orEmpty()) }
    var chunksText by remember(item.id) { mutableStateOf(item.chunks.joinToString(" / ")) }
    var category by remember(item.id) { mutableStateOf(item.category) }

    val cjkCount = remember(chineseMeaning) { ChineseCorpusProcessor.countCjkChars(chineseMeaning) }
    val parsedChunks = remember(chunksText) {
        chunksText.split('/', '\n').map(String::trim).filter(String::isNotEmpty)
    }
    val chunksMatchEnglish = remember(englishText, parsedChunks) {
        parsedChunks.isEmpty() ||
            VocalLabExportFormatter.validatedChunks(englishText, parsedChunks).isNotEmpty()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.corpus_edit_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = titleZh,
                    onValueChange = { titleZh = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.corpus_field_title_zh)) }
                )

                OutlinedTextField(
                    value = chineseMeaning,
                    onValueChange = { chineseMeaning = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("corpus_edit_input"),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text(stringResource(R.string.corpus_field_chinese_meaning)) }
                )

                OutlinedTextField(
                    value = englishText,
                    onValueChange = { englishText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("corpus_edit_english_input"),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text(stringResource(R.string.corpus_field_english_text)) },
                    placeholder = { Text(stringResource(R.string.corpus_field_english_placeholder)) }
                )

                Text(
                    text = stringResource(R.string.corpus_field_level),
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    VocalLabLevel.entries.forEach { option ->
                        FilterChip(
                            selected = level == option,
                            onClick = { level = option },
                            label = { Text(stringResource(vocalLabLevelLabelRes(option))) }
                        )
                    }
                }

                OutlinedTextField(
                    value = ipaUs,
                    onValueChange = { ipaUs = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.corpus_field_ipa_us)) }
                )

                OutlinedTextField(
                    value = ipaUk,
                    onValueChange = { ipaUk = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text(stringResource(R.string.corpus_field_ipa_uk)) }
                )

                OutlinedTextField(
                    value = focusHintZh,
                    onValueChange = { focusHintZh = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3,
                    label = { Text(stringResource(R.string.corpus_field_focus_hint)) }
                )

                OutlinedTextField(
                    value = chunksText,
                    onValueChange = { chunksText = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3,
                    isError = !chunksMatchEnglish,
                    label = { Text(stringResource(R.string.corpus_field_chunks)) },
                    supportingText = {
                        Text(
                            stringResource(
                                if (chunksMatchEnglish) {
                                    R.string.corpus_field_chunks_hint
                                } else {
                                    R.string.corpus_field_chunks_mismatch
                                }
                            )
                        )
                    }
                )

                Text(
                    text = stringResource(R.string.corpus_field_category),
                    style = MaterialTheme.typography.labelMedium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CorpusCategory.entries.forEach { option ->
                        FilterChip(
                            selected = category == option,
                            onClick = { category = option },
                            label = { Text(stringResource(categoryLabelRes(option))) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        titleZh,
                        chineseMeaning,
                        englishText.trim().takeIf(String::isNotEmpty),
                        level,
                        ipaUs.trim().takeIf(String::isNotEmpty),
                        ipaUk.trim().takeIf(String::isNotEmpty),
                        focusHintZh.trim().takeIf(String::isNotEmpty),
                        if (chunksMatchEnglish) parsedChunks else emptyList(),
                        category
                    )
                },
                enabled = cjkCount >= 2,
                modifier = Modifier.testTag("corpus_edit_save_button")
            ) {
                Text(stringResource(R.string.remote_ai_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
