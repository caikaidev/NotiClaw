package dev.ian.noticlaw.ui.status

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.onboarding.PermissionStep
import dev.ian.noticlaw.ui.onboarding.SystemSettings
import dev.ian.noticlaw.ui.theme.BrandPineTeal
import dev.ian.noticlaw.ui.theme.BrandPineTealDark

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusScreen(
    onBack: () -> Unit,
    onOpenForwardSettings: () -> Unit,
    viewModel: StatusViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.currentStateFlow.collect { lifecycleState ->
            if (lifecycleState == Lifecycle.State.RESUMED) viewModel.refresh()
        }
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.refresh() }
    val smsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { viewModel.refresh() }

    fun open(intents: List<android.content.Intent>) {
        SystemSettings.open(context, intents)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.status_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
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
                    .padding(horizontal = 20.dp)
                    .padding(top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SummaryCard(state.entries)
                state.entries.forEach { entry ->
                    val hasActions = entryHasActions(entry, state)
                    StatusCard(
                        entry = entry,
                        queueText = queueText(state),
                        hasActions = hasActions
                    ) {
                        when (entry.check) {
                            StatusCheck.NOTIFICATION_ACCESS -> ActionButton(R.string.status_action_open_settings) {
                                open(SystemSettings.intentsFor(context, PermissionStep.NOTIFICATION_ACCESS))
                            }
                            StatusCheck.LISTENER_CONNECTED -> if (entry.level == StatusLevel.WARNING) {
                                ActionButton(R.string.status_action_reconnect) { viewModel.reconnectListener() }
                                ActionButton(R.string.status_action_open_settings, primary = false) {
                                    open(SystemSettings.intentsFor(context, PermissionStep.NOTIFICATION_ACCESS))
                                }
                            }
                            StatusCheck.POST_NOTIFICATIONS -> if (entry.level != StatusLevel.OK) {
                                ActionButton(R.string.status_action_allow) {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        open(SystemSettings.intentsFor(context, PermissionStep.POST_NOTIFICATIONS))
                                    }
                                }
                            }
                            StatusCheck.BATTERY_OPTIMIZATION -> if (entry.level != StatusLevel.OK) {
                                ActionButton(R.string.status_action_allow) {
                                    open(SystemSettings.intentsFor(context, PermissionStep.BATTERY_OPTIMIZATION))
                                }
                            }
                            StatusCheck.KEEP_ALIVE -> Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.status_keep_alive_switch),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = state.keepAliveEnabled,
                                    onCheckedChange = viewModel::setKeepAlive,
                                    modifier = Modifier.testTag("status_keep_alive_switch")
                                )
                            }
                            StatusCheck.FORWARD_TARGETS -> if (entry.level != StatusLevel.OK) {
                                ActionButton(R.string.status_action_forward_settings) { onOpenForwardSettings() }
                            }
                            StatusCheck.SMS_PERMISSION -> if (entry.level != StatusLevel.OK) {
                                ActionButton(R.string.status_action_allow) {
                                    smsPermissionLauncher.launch(
                                        arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_PHONE_STATE)
                                    )
                                }
                            }
                            StatusCheck.FORWARD_QUEUE -> if (state.queue.waiting > 0 || state.queue.failed > 0) {
                                ActionButton(R.string.status_action_retry_now) { viewModel.retryQueueNow() }
                            }
                            StatusCheck.OEM_AUTOSTART -> {
                                ActionButton(R.string.status_action_open_settings) {
                                    open(SystemSettings.oemAutostart(context))
                                }
                                AcknowledgeButton(entry) { viewModel.setAcknowledged(entry.check, it) }
                            }
                            StatusCheck.OEM_BACKGROUND_POWER -> {
                                ActionButton(R.string.status_action_open_settings) {
                                    open(SystemSettings.oemBackgroundPower(context))
                                }
                                AcknowledgeButton(entry) { viewModel.setAcknowledged(entry.check, it) }
                            }
                            StatusCheck.OEM_LOCK_RECENTS -> AcknowledgeButton(entry) {
                                viewModel.setAcknowledged(entry.check, it)
                            }
                            StatusCheck.OEM_SMS_CODE_PROTECTION -> {
                                ActionButton(R.string.status_action_open_messages) {
                                    open(SystemSettings.messagingApp(context))
                                }
                                AcknowledgeButton(entry) { viewModel.setAcknowledged(entry.check, it) }
                            }
                        }
                    }
                }
                state.retryMessage?.let { count ->
                    HintText(
                        text = pluralStringResource(R.plurals.status_retry_scheduled, count, count),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                HintText(
                    text = stringResource(R.string.status_footer_hint),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                )
            }
        }
    }
}

private fun entryHasActions(entry: StatusEntry, state: StatusUiState): Boolean = when (entry.check) {
    StatusCheck.NOTIFICATION_ACCESS,
    StatusCheck.KEEP_ALIVE,
    StatusCheck.OEM_AUTOSTART,
    StatusCheck.OEM_BACKGROUND_POWER,
    StatusCheck.OEM_LOCK_RECENTS,
    StatusCheck.OEM_SMS_CODE_PROTECTION -> true
    StatusCheck.LISTENER_CONNECTED -> entry.level == StatusLevel.WARNING
    StatusCheck.POST_NOTIFICATIONS,
    StatusCheck.BATTERY_OPTIMIZATION,
    StatusCheck.FORWARD_TARGETS,
    StatusCheck.SMS_PERMISSION -> entry.level != StatusLevel.OK
    StatusCheck.FORWARD_QUEUE -> state.queue.waiting > 0 || state.queue.failed > 0
}

@Composable
private fun queueText(state: StatusUiState): String = stringResource(
    R.string.status_forward_queue_counts,
    state.queue.pending,
    state.queue.parked,
    state.queue.failed
)

@Composable
private fun SummaryCard(entries: List<StatusEntry>) {
    val darkTheme = isSystemInDarkTheme()
    val issues = StatusReport.issueCount(entries)
    val error = StatusReport.hasError(entries)
    val container = when {
        error -> MaterialTheme.colorScheme.errorContainer
        issues > 0 -> MaterialTheme.colorScheme.tertiaryContainer
        darkTheme -> BrandPineTealDark
        else -> BrandPineTeal
    }
    val content = when {
        error -> MaterialTheme.colorScheme.onErrorContainer
        issues > 0 -> MaterialTheme.colorScheme.onTertiaryContainer
        darkTheme -> Color(0xFFE6F4F3)
        else -> Color.White
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("status_summary"),
        shape = MaterialTheme.shapes.extraLarge,
        color = container,
        contentColor = content
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (issues == 0) {
                    stringResource(R.string.status_summary_ok)
                } else {
                    pluralStringResource(R.plurals.status_summary_issues, issues, issues)
                },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = stringResource(
                    if (issues == 0) R.string.status_summary_ok_desc else R.string.status_summary_issues_desc
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = content.copy(alpha = 0.85f)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusCard(
    entry: StatusEntry,
    queueText: String,
    hasActions: Boolean,
    actions: @Composable () -> Unit
) {
    val (icon, tint) = levelVisual(entry.level)
    val (badgeContainer, badgeContent) = levelBadgeColors(entry.level)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("status_${entry.check.name.lowercase()}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(titleRes(entry.check)),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Tag(
                            text = stringResource(levelLabel(entry.level)),
                            containerColor = badgeContainer,
                            contentColor = badgeContent
                        )
                    }
                    Text(
                        text = if (entry.check == StatusCheck.FORWARD_QUEUE) {
                            queueText
                        } else {
                            stringResource(descRes(entry.check))
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (hasActions) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { actions() }
            }
        }
    }
}

@Composable
private fun ActionButton(@StringRes label: Int, primary: Boolean = true, onClick: () -> Unit) {
    if (primary) {
        FilledTonalButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(label))
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(label))
        }
    }
}

@Composable
private fun AcknowledgeButton(entry: StatusEntry, onChange: (Boolean) -> Unit) {
    val done = entry.level == StatusLevel.OK
    OutlinedButton(onClick = { onChange(!done) }, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(if (done) R.string.status_action_undo_done else R.string.status_action_mark_done))
    }
}

@Composable
private fun levelVisual(level: StatusLevel): Pair<ImageVector, Color> = when (level) {
    StatusLevel.OK -> Icons.Default.CheckCircle to MaterialTheme.colorScheme.primary
    StatusLevel.OPTIONAL -> Icons.Default.Info to MaterialTheme.colorScheme.onSurfaceVariant
    StatusLevel.MANUAL -> Icons.Default.Info to MaterialTheme.colorScheme.tertiary
    StatusLevel.CHECKING -> Icons.Default.Info to MaterialTheme.colorScheme.onSurfaceVariant
    StatusLevel.WARNING -> Icons.Default.Warning to MaterialTheme.colorScheme.tertiary
    StatusLevel.ERROR -> Icons.Default.Warning to MaterialTheme.colorScheme.error
}

@Composable
private fun levelBadgeColors(level: StatusLevel): Pair<Color, Color> = when (level) {
    StatusLevel.OK -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    StatusLevel.OPTIONAL,
    StatusLevel.CHECKING -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    StatusLevel.MANUAL,
    StatusLevel.WARNING -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
    StatusLevel.ERROR -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
}

private fun levelLabel(level: StatusLevel): Int = when (level) {
    StatusLevel.OK -> R.string.status_level_ok
    StatusLevel.OPTIONAL -> R.string.status_level_optional
    StatusLevel.MANUAL -> R.string.status_level_manual
    StatusLevel.CHECKING -> R.string.status_level_checking
    StatusLevel.WARNING -> R.string.status_level_warning
    StatusLevel.ERROR -> R.string.status_level_error
}

private fun titleRes(check: StatusCheck): Int = when (check) {
    StatusCheck.NOTIFICATION_ACCESS -> R.string.status_notification_access_title
    StatusCheck.LISTENER_CONNECTED -> R.string.status_listener_connected_title
    StatusCheck.POST_NOTIFICATIONS -> R.string.status_post_notifications_title
    StatusCheck.BATTERY_OPTIMIZATION -> R.string.status_battery_title
    StatusCheck.KEEP_ALIVE -> R.string.status_keep_alive_title
    StatusCheck.FORWARD_TARGETS -> R.string.status_forward_targets_title
    StatusCheck.SMS_PERMISSION -> R.string.status_sms_permission_title
    StatusCheck.FORWARD_QUEUE -> R.string.status_forward_queue_title
    StatusCheck.OEM_AUTOSTART -> R.string.status_oem_autostart_title
    StatusCheck.OEM_BACKGROUND_POWER -> R.string.status_oem_background_power_title
    StatusCheck.OEM_LOCK_RECENTS -> R.string.status_oem_lock_recents_title
    StatusCheck.OEM_SMS_CODE_PROTECTION -> R.string.status_oem_sms_code_protection_title
}

private fun descRes(check: StatusCheck): Int = when (check) {
    StatusCheck.NOTIFICATION_ACCESS -> R.string.status_notification_access_desc
    StatusCheck.LISTENER_CONNECTED -> R.string.status_listener_connected_desc
    StatusCheck.POST_NOTIFICATIONS -> R.string.status_post_notifications_desc
    StatusCheck.BATTERY_OPTIMIZATION -> R.string.status_battery_desc
    StatusCheck.KEEP_ALIVE -> R.string.status_keep_alive_desc
    StatusCheck.FORWARD_TARGETS -> R.string.status_forward_targets_desc
    StatusCheck.SMS_PERMISSION -> R.string.status_sms_permission_desc
    StatusCheck.FORWARD_QUEUE -> R.string.status_forward_queue_title
    StatusCheck.OEM_AUTOSTART -> R.string.status_oem_autostart_desc
    StatusCheck.OEM_BACKGROUND_POWER -> R.string.status_oem_background_power_desc
    StatusCheck.OEM_LOCK_RECENTS -> R.string.status_oem_lock_recents_desc
    StatusCheck.OEM_SMS_CODE_PROTECTION -> R.string.status_oem_sms_code_protection_desc
}
