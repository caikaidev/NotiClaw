package dev.ian.noticlaw.ui.messages

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.message.MessageExportFormat
import dev.ian.noticlaw.domain.message.MessageLabel
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.components.Tag

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MessageSamplesScreen(
    onBack: () -> Unit,
    viewModel: MessageSamplesViewModel = viewModel()
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    val count by viewModel.count.collectAsStateWithLifecycle(initialValue = 0)
    val labelCounts by viewModel.labelCounts.collectAsStateWithLifecycle(initialValue = emptyMap())
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }

    val jsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(MessageExportFormat.JSON.mimeType)
    ) { uri -> uri?.let { viewModel.export(it, MessageExportFormat.JSON) } }
    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(MessageExportFormat.CSV.mimeType)
    ) { uri -> uri?.let { viewModel.export(it, MessageExportFormat.CSV) } }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.message_samples_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SectionCard {
                    SwitchRow(
                        title = stringResource(R.string.message_samples_collect),
                        description = stringResource(R.string.message_samples_privacy),
                        checked = config.messageSamplesEnabled,
                        onCheckedChange = viewModel::setCollectionEnabled
                    )
                }

                SectionCard(title = pluralStringResource(R.plurals.message_samples_stats_title, count, count)) {
                    if (labelCounts.isEmpty()) {
                        HintText(stringResource(R.string.message_samples_empty))
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MessageLabel.entries.forEach { label ->
                                val n = labelCounts[label] ?: 0
                                if (n > 0) Tag(text = "${stringResource(labelRes(label))} $n")
                            }
                        }
                    }
                }

                SectionCard(title = stringResource(R.string.message_samples_export_title)) {
                    HintText(stringResource(R.string.message_samples_redaction_hint))
                    SwitchRow(
                        title = stringResource(R.string.message_samples_mask_phones),
                        checked = config.exportMaskPhoneNumbers,
                        onCheckedChange = viewModel::setMaskPhones
                    )
                    SwitchRow(
                        title = stringResource(R.string.message_samples_mask_codes),
                        checked = config.exportMaskVerificationCodes,
                        onCheckedChange = viewModel::setMaskCodes
                    )
                    SwitchRow(
                        title = stringResource(R.string.message_samples_mask_amounts),
                        checked = config.exportMaskAmounts,
                        onCheckedChange = viewModel::setMaskAmounts
                    )
                    if (!config.exportMaskPhoneNumbers || !config.exportMaskVerificationCodes || !config.exportMaskAmounts) {
                        HintText(
                            text = stringResource(R.string.message_samples_unmasked_warning),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { jsonLauncher.launch(viewModel.suggestedFileName(MessageExportFormat.JSON)) },
                            enabled = count > 0 && exportState != MessageExportState.Running,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("message_samples_export_json")
                        ) { Text(stringResource(R.string.message_samples_export_json)) }
                        Button(
                            onClick = { csvLauncher.launch(viewModel.suggestedFileName(MessageExportFormat.CSV)) },
                            enabled = count > 0 && exportState != MessageExportState.Running,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("message_samples_export_csv")
                        ) { Text(stringResource(R.string.message_samples_export_csv)) }
                    }
                    when (val state = exportState) {
                        MessageExportState.Idle -> Unit
                        MessageExportState.Running -> HintText(stringResource(R.string.message_samples_exporting))
                        is MessageExportState.Done -> HintText(
                            text = pluralStringResource(R.plurals.message_samples_exported, state.count, state.count),
                            color = MaterialTheme.colorScheme.primary
                        )
                        is MessageExportState.Cleared -> HintText(
                            text = pluralStringResource(R.plurals.message_samples_cleared, state.count, state.count),
                            color = MaterialTheme.colorScheme.primary
                        )
                        is MessageExportState.Failed -> HintText(
                            text = stringResource(R.string.message_samples_export_failed, state.reason),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                OutlinedButton(
                    onClick = { confirmClear = true },
                    enabled = count > 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.message_samples_clear)) }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.message_samples_clear)) },
            text = { Text(stringResource(R.string.message_samples_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text(stringResource(R.string.message_samples_clear_action)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.forward_risk_cancel))
                }
            }
        )
    }
}

private fun labelRes(label: MessageLabel): Int = when (label) {
    MessageLabel.VERIFICATION_CODE -> R.string.message_label_verification_code
    MessageLabel.CHARGE -> R.string.message_label_charge
    MessageLabel.URGENT -> R.string.message_label_urgent
    MessageLabel.LOGISTICS -> R.string.message_label_logistics
    MessageLabel.PROMOTION -> R.string.message_label_promotion
    MessageLabel.OTHER -> R.string.message_label_other
}
