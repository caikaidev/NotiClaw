package dev.ian.noticlaw.ui.auditlog

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.forward.ForwardStatus
import dev.ian.noticlaw.ui.components.AppIcon
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.components.rememberAppLabel
import dev.ian.noticlaw.ui.theme.NotiClawMotion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AuditLogFilter {
    ALL,
    HIGH,
    FORWARDED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditLogScreen(
    onBack: () -> Unit,
    viewModel: AuditLogViewModel = viewModel()
) {
    val logs by viewModel.logs.collectAsStateWithLifecycle(initialValue = emptyList())
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var selectedFilter by rememberSaveable { mutableStateOf(AuditLogFilter.ALL) }

    val filteredLogs = remember(logs, selectedFilter) {
        when (selectedFilter) {
            AuditLogFilter.ALL -> logs
            AuditLogFilter.HIGH -> logs.filter { it.verdict == Priority.HIGH.name }
            AuditLogFilter.FORWARDED -> logs.filter { it.forwardStatus != null }
        }
    }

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
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            MediumTopAppBar(
                title = { Text(stringResource(R.string.audit_log_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("audit_log_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            exportLauncher.launch(viewModel.suggestedBundleName())
                        },
                        enabled = exportState !is SupportBundleExportState.Exporting,
                        modifier = Modifier.testTag("audit_log_export_button")
                    ) {
                        Text(
                            if (exportState is SupportBundleExportState.Exporting) {
                                stringResource(R.string.exporting_support_bundle)
                            } else {
                                stringResource(R.string.export_support_bundle)
                            }
                        )
                    }
                },
                scrollBehavior = scrollBehavior
            )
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
                if (logs.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedFilter == AuditLogFilter.ALL,
                            onClick = { selectedFilter = AuditLogFilter.ALL },
                            label = { Text("${stringResource(R.string.audit_filter_all)} (${logs.size})") },
                            modifier = Modifier.testTag("audit_filter_all")
                        )
                        FilterChip(
                            selected = selectedFilter == AuditLogFilter.HIGH,
                            onClick = { selectedFilter = AuditLogFilter.HIGH },
                            label = { Text(stringResource(R.string.audit_filter_high)) },
                            modifier = Modifier.testTag("audit_filter_high")
                        )
                        FilterChip(
                            selected = selectedFilter == AuditLogFilter.FORWARDED,
                            onClick = { selectedFilter = AuditLogFilter.FORWARDED },
                            label = { Text(stringResource(R.string.audit_filter_forwarded)) },
                            modifier = Modifier.testTag("audit_filter_forwarded")
                        )
                    }
                }

                AnimatedContent(
                    targetState = filteredLogs.isEmpty(),
                    modifier = Modifier.weight(1f),
                    transitionSpec = {
                        fadeIn(NotiClawMotion.effectsDefault()) togetherWith
                            fadeOut(NotiClawMotion.effectsFast())
                    },
                    label = "audit_log_content"
                ) { isEmpty ->
                    if (isEmpty) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(horizontal = 24.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.size(64.dp),
                                    shape = MaterialTheme.shapes.extraLarge,
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.List,
                                            contentDescription = null,
                                            modifier = Modifier.size(30.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Text(
                                    text = stringResource(
                                        if (logs.isEmpty()) {
                                            R.string.no_logs_title
                                        } else {
                                            R.string.audit_empty_filter_title
                                        }
                                    ),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                HintText(
                                    stringResource(
                                        if (logs.isEmpty()) {
                                            R.string.no_logs_desc
                                        } else {
                                            R.string.audit_empty_filter_desc
                                        }
                                    )
                                )
                            }
                        }
                    } else {
                        val todayFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
                        val dateFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 6.dp,
                                bottom = 24.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(filteredLogs, key = { it.id }) { log ->
                                val time = Date(log.timestamp)
                                AuditLogItem(
                                    log = log,
                                    time = if (DateUtils.isToday(log.timestamp)) {
                                        todayFormat.format(time)
                                    } else {
                                        dateFormat.format(time)
                                    },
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
    }
}

@Composable
private fun AuditLogItem(
    log: AuditLogEntity,
    time: String,
    modifier: Modifier = Modifier
) {
    val appName = rememberAppLabel(log.packageName)
    var expanded by rememberSaveable(log.id) { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable { expanded = !expanded }
            .animateContentSize(animationSpec = NotiClawMotion.spatialDefault())
            .testTag("audit_log_item_${log.id}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            AppIcon(packageName = log.packageName, appName = appName)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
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
                        maxLines = if (expanded) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                log.text?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                DecisionTags(log)
                log.reason?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
                if (expanded) {
                    log.pluginTrace?.takeIf(String::isNotBlank)?.let { trace ->
                        HintText(
                            text = stringResource(R.string.audit_plugin_trace, trace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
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
        modifier = Modifier.padding(vertical = 2.dp),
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
                Tag(
                    text = stringResource(it),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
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
