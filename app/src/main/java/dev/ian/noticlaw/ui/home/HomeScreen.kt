package dev.ian.noticlaw.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ui.components.AnimatedCountText
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.NavigationGroup
import dev.ian.noticlaw.ui.components.NavigationRow
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.status.StatusReport
import dev.ian.noticlaw.ui.status.StatusViewModel
import dev.ian.noticlaw.ui.theme.NotiClawMotion
import dev.ian.noticlaw.ui.utils.PermissionUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToSettings: () -> Unit,
    onNavigateToMonitoredApps: () -> Unit,
    onNavigateToAuditLog: () -> Unit,
    onNavigateToCorpus: () -> Unit,
    onNavigateToStatus: () -> Unit = {},
    onNavigateToMessageSamples: () -> Unit = {},
    viewModel: HomeViewModel = viewModel(),
    statusViewModel: StatusViewModel = viewModel()
) {
    val statusState by statusViewModel.state.collectAsStateWithLifecycle()
    val statusIssues = StatusReport.issueCount(statusState.entries)
    val messageSampleCount by viewModel.messageSampleCount.collectAsStateWithLifecycle(initialValue = 0)
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    val totalCount by viewModel.totalCount.collectAsStateWithLifecycle(initialValue = 0)
    val noiseCount by viewModel.noiseCount.collectAsStateWithLifecycle(initialValue = 0)
    val corpusCount by viewModel.corpusCount.collectAsStateWithLifecycle(initialValue = 0)
    val monitoredCount by viewModel.monitoredCount.collectAsStateWithLifecycle(initialValue = 0)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    var hasNotificationPermission by remember(context) {
        mutableStateOf(PermissionUtils.isNotificationListenerEnabled(context))
    }
    var canPostNotifications by remember(context) {
        mutableStateOf(canPostNotifications(context))
    }
    fun refreshPermissions() {
        hasNotificationPermission = PermissionUtils.isNotificationListenerEnabled(context)
        canPostNotifications = canPostNotifications(context)
    }

    LaunchedEffect(lifecycleOwner, context) {
        lifecycleOwner.lifecycle.currentStateFlow.collect { state ->
            if (state == Lifecycle.State.RESUMED) {
                refreshPermissions()
                statusViewModel.refresh()
            }
        }
    }

    val notificationAccessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissions()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        canPostNotifications = granted
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            LargeTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.home_title),
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(
                        onClick = onNavigateToSettings,
                        modifier = Modifier.testTag("home_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.settings)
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
                    .widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                StatusCard(
                    running = hasNotificationPermission,
                    monitoredCount = monitoredCount,
                    onGrantAccess = {
                        notificationAccessLauncher.launch(
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        )
                    },
                    onChooseApps = onNavigateToMonitoredApps
                )

                ExpandableSection(
                    visible = !canPostNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ) {
                    SectionCard(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = stringResource(R.string.post_notification_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        HintText(
                            text = stringResource(R.string.post_notification_desc),
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                        )
                        FilledTonalButton(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationPermissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS
                                    )
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.End)
                                .testTag("home_allow_notifications_button")
                        ) {
                            Text(stringResource(R.string.post_notification_button))
                        }
                    }
                }

                StatusShortcut(issues = statusIssues, onClick = onNavigateToStatus)

                // With very large system fonts two tiles side by side truncate their numbers.
                if (largeFont) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_stat_processed"),
                            label = stringResource(R.string.stat_processed),
                            value = totalCount,
                            accentColor = MaterialTheme.colorScheme.primary,
                            onClick = onNavigateToAuditLog
                        )
                        StatTile(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("home_stat_filtered"),
                            label = stringResource(R.string.stat_noise_filtered),
                            value = noiseCount,
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            onClick = onNavigateToAuditLog
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StatTile(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_processed"),
                            label = stringResource(R.string.stat_processed),
                            value = totalCount,
                            accentColor = MaterialTheme.colorScheme.primary,
                            onClick = onNavigateToAuditLog
                        )
                        StatTile(
                            modifier = Modifier
                                .weight(1f)
                                .testTag("home_stat_filtered"),
                            label = stringResource(R.string.stat_noise_filtered),
                            value = noiseCount,
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            onClick = onNavigateToAuditLog
                        )
                    }
                }

                NavigationGroup {
                    NavigationRow(
                        icon = Icons.Default.Notifications,
                        title = stringResource(R.string.monitored_apps_title),
                        summary = stringResource(R.string.home_monitored_apps_summary, monitoredCount),
                        badge = if (monitoredCount > 0) "$monitoredCount" else null,
                        iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        onClick = onNavigateToMonitoredApps,
                        modifier = Modifier.testTag("home_monitored_apps_row")
                    )
                    GroupDivider()
                    NavigationRow(
                        icon = Icons.AutoMirrored.Filled.List,
                        title = stringResource(R.string.audit_log_title),
                        summary = stringResource(R.string.audit_log_summary),
                        onClick = onNavigateToAuditLog,
                        modifier = Modifier.testTag("home_audit_log_row")
                    )
                    GroupDivider()
                    NavigationRow(
                        icon = ImageVector.vectorResource(R.drawable.ic_corpus_book),
                        title = stringResource(R.string.corpus_title),
                        summary = if (corpusCount > 0) {
                            stringResource(R.string.corpus_home_summary_count, corpusCount)
                        } else {
                            stringResource(R.string.corpus_home_summary_empty)
                        },
                        badge = if (corpusCount > 0) "$corpusCount" else null,
                        iconContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        iconContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        onClick = onNavigateToCorpus,
                        modifier = Modifier.testTag("home_corpus_row")
                    )
                    GroupDivider()
                    NavigationRow(
                        icon = ImageVector.vectorResource(R.drawable.ic_corpus_export),
                        title = stringResource(R.string.message_samples_title),
                        summary = pluralStringResource(R.plurals.message_samples_home_summary, messageSampleCount, messageSampleCount),
                        badge = if (messageSampleCount > 0) "$messageSampleCount" else null,
                        onClick = onNavigateToMessageSamples,
                        modifier = Modifier.testTag("home_message_samples_row")
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    running: Boolean,
    monitoredCount: Int,
    onGrantAccess: () -> Unit,
    onChooseApps: () -> Unit
) {
    val containerColor by animateColorAsState(
        targetValue = if (running) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "status_card_container"
    )
    val contentColor by animateColorAsState(
        targetValue = if (running) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "status_card_content"
    )
    val pulseTransition = rememberInfiniteTransition(label = "guardian_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.24f,
        targetValue = 0.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_status_card"),
        shape = MaterialTheme.shapes.extraLarge,
        color = containerColor,
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(52.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (running) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .graphicsLayer {
                                    scaleX = pulseScale
                                    scaleY = pulseScale
                                    alpha = pulseAlpha
                                }
                                .clip(CircleShape)
                                .background(contentColor)
                        )
                    }
                    Surface(
                        modifier = Modifier.size(44.dp),
                        shape = CircleShape,
                        color = contentColor.copy(alpha = 0.14f),
                        contentColor = contentColor
                    ) {
                        AnimatedContent(
                            targetState = running,
                            transitionSpec = { NotiClawMotion.badgePopTransform() },
                            label = "status_icon"
                        ) { active ->
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (active) Icons.Default.CheckCircle else Icons.Default.Warning,
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(
                            if (running) R.string.home_status_running else R.string.home_status_stopped
                        ),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = when {
                            !running -> stringResource(R.string.notification_access_desc)
                            monitoredCount == 0 -> stringResource(R.string.home_status_no_apps)
                            else -> pluralStringResource(
                                R.plurals.home_status_monitoring,
                                monitoredCount,
                                monitoredCount
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = contentColor.copy(alpha = 0.85f)
                    )
                }
            }
            ExpandableSection(visible = !running || monitoredCount == 0) {
                if (!running) {
                    Button(
                        onClick = onGrantAccess,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("home_grant_permission_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text(stringResource(R.string.grant_permission))
                    }
                } else {
                    Button(
                        onClick = onChooseApps,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("home_choose_apps_button")
                    ) {
                        Text(stringResource(R.string.choose_apps))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusShortcut(issues: Int, onClick: () -> Unit) {
    val container = if (issues > 0) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (issues > 0) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(onClick = onClick)
            .testTag("home_status_shortcut"),
        shape = MaterialTheme.shapes.extraLarge,
        color = container,
        contentColor = content
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 56.dp)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = if (issues > 0) Icons.Default.Warning else Icons.Default.CheckCircle,
                contentDescription = null
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.status_title),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = if (issues > 0) {
                        pluralStringResource(R.plurals.status_summary_issues, issues, issues)
                    } else {
                        stringResource(R.string.status_summary_ok)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = content.copy(alpha = 0.85f)
                )
            }
        }
    }
}

private const val LARGE_FONT_SCALE = 1.3f

@Composable
private fun StatTile(
    label: String,
    value: Int,
    accentColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.97f else 1f,
        animationSpec = NotiClawMotion.spatialFast(),
        label = "stat_tile_scale"
    )

    Surface(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(MaterialTheme.shapes.extraLarge)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                onClick = onClick
            ),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AnimatedCountText(
                count = value,
                style = MaterialTheme.typography.displaySmall,
                color = accentColor,
                fontWeight = FontWeight.SemiBold
            )
            HintText(label)
        }
    }
}

private fun canPostNotifications(context: android.content.Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
