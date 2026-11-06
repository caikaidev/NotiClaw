package dev.ian.noticlaw.ui.auditlog

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.R
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.forward.ForwardStatus
import dev.ian.noticlaw.ui.components.AppIcon
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.components.rememberAppLabel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditLogScreen(
    onBack: () -> Unit,
    viewModel: AuditLogViewModel = viewModel()
) {
    val logs by viewModel.logs.collectAsState(initial = emptyList())
    val exportState by viewModel.exportState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { destination ->
        destination?.let(viewModel::exportSupportBundle)
    }
    val exportMessage = when (val state = exportState) {
        SupportBundleExportState.Idle,
        SupportBundleExportState.Exporting -> null
        is SupportBundleExportState.Success -> stringResource(R.string.support_bundle_exported)
        is SupportBundleExportState.Failure -> stringResource(
            R.string.support_bundle_export_failed,
            state.reason
        )
    }

    LaunchedEffect(exportMessage) {
        if (exportMessage != null) {
            snackbarHostState.showSnackbar(exportMessage)
            viewModel.consumeExportResult()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.audit_log_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    if (BuildConfig.DISTRIBUTION == "dev") {
                        TextButton(
                            onClick = {
                                exportLauncher.launch(viewModel.suggestedBundleName())
                            },
                            enabled = exportState !is SupportBundleExportState.Exporting
                        ) {
                            Text(
                                if (exportState is SupportBundleExportState.Exporting) {
                                    stringResource(R.string.exporting_support_bundle)
                                } else {
                                    stringResource(R.string.export_support_bundle)
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (logs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.outline
                    )
                    Text(
                        text = stringResource(R.string.no_logs_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    HintText(stringResource(R.string.no_logs_desc))
                }
            }
        } else {
            val todayFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
            val dateFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                itemsIndexed(logs, key = { _, log -> log.id }) { index, log ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 72.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                    val time = Date(log.timestamp)
                    AuditLogItem(
                        log = log,
                        time = if (DateUtils.isToday(log.timestamp)) {
                            todayFormat.format(time)
                        } else {
                            dateFormat.format(time)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AuditLogItem(log: AuditLogEntity, time: String) {
    val appName = rememberAppLabel(log.packageName)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        AppIcon(packageName = log.packageName, appName = appName)
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = appName,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            log.title?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            log.text?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            DecisionTags(log)
            log.reason?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (BuildConfig.DISTRIBUTION == "dev") {
                HintText(
                    text = listOfNotNull(
                        log.decisionSource ?: log.pluginName,
                        log.observationStatus,
                        log.actionTaken,
                        log.forwardStatus
                    ).joinToString(" · "),
                    color = MaterialTheme.colorScheme.outline
                )
                log.fallbackReason?.let {
                    HintText(
                        text = stringResource(R.string.audit_ai_skipped, it),
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }
    }
}

@Composable
private fun DecisionTags(log: AuditLogEntity) {
    val priorityLabel = when (log.verdict) {
        Priority.HIGH.name -> R.string.priority_high
        Priority.NORMAL.name -> R.string.priority_normal
        Priority.LOW.name -> R.string.priority_low
        else -> null
    }
    val actionLabel = when (log.actionTaken) {
        ActionDirective.RE_NOTIFY.name -> R.string.action_re_notified
        ActionDirective.DISMISS.name -> R.string.action_dismissed
        else -> null
    }
    val forwardLabel = when (log.forwardStatus) {
        ForwardStatus.SUCCESS.name -> R.string.forward_status_sent
        ForwardStatus.FAILED.name, ForwardStatus.PARTIAL.name -> R.string.forward_status_failed
        ForwardStatus.SKIPPED.name -> R.string.forward_status_skipped
        else -> null
    }
    if (priorityLabel == null && actionLabel == null && forwardLabel == null) {
        return
    }
    Row(
        modifier = Modifier.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        priorityLabel?.let {
            when (log.verdict) {
                Priority.HIGH.name -> Tag(
                    text = stringResource(it),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Priority.LOW.name -> Tag(
                    text = stringResource(it),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> Tag(text = stringResource(it))
            }
        }
        actionLabel?.let { Tag(text = stringResource(it)) }
        forwardLabel?.let {
            if (log.forwardStatus == ForwardStatus.SUCCESS.name) {
                Tag(text = stringResource(it))
            } else if (log.forwardStatus == ForwardStatus.SKIPPED.name) {
                Tag(
                    text = stringResource(it),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Tag(
                    text = stringResource(it),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}
