package dev.ian.noticlaw.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ai.local.LocalModelInfo
import dev.ian.noticlaw.ai.local.ModelDisplayNameParser
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.forward.ForwardStatus
import dev.ian.noticlaw.forward.ForwardTargetType
import dev.ian.noticlaw.ui.components.AnimatedCountText
import dev.ian.noticlaw.ui.components.AppIcon
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.NavigationGroup
import dev.ian.noticlaw.ui.components.NavigationRow
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.components.rememberAppLabel
import dev.ian.noticlaw.ui.status.StatusReport
import dev.ian.noticlaw.ui.status.StatusViewModel
import dev.ian.noticlaw.ui.theme.BrandPineTeal
import dev.ian.noticlaw.ui.theme.BrandPineTealDark
import dev.ian.noticlaw.ui.theme.NotiClawMotion
import dev.ian.noticlaw.ui.utils.PermissionUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToSettings: () -> Unit,
    onNavigateToMonitoredApps: () -> Unit,
    onNavigateToForwardSettings: () -> Unit = onNavigateToSettings,
    onNavigateToModelSettings: () -> Unit = onNavigateToSettings,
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
    val forwardConfig by viewModel.forwardConfig.collectAsStateWithLifecycle()
    val forwardQueue by viewModel.forwardQueueCounts.collectAsStateWithLifecycle(
        initialValue = ForwardQueueCounts()
    )
    val recentLogs by viewModel.recentLogs.collectAsStateWithLifecycle(initialValue = emptyList())
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsStateWithLifecycle()
    val remoteActive = RoutingAnalyzer.isRemoteActive(remoteAiConfig)
    var activeLocalModel by remember { mutableStateOf<LocalModelInfo?>(null) }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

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
                activeLocalModel = viewModel.loadActiveLocalModel()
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

    val modelSummary = when {
        remoteActive -> stringResource(R.string.status_model_cloud)
        activeLocalModel != null -> ModelDisplayNameParser.formatSummary(
            info = activeLocalModel!!,
            fallbackLabel = stringResource(R.string.local_model_title)
        )
        else -> stringResource(R.string.settings_model_none)
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.home_title),
                        style = MaterialTheme.typography.titleLarge,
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
                            contentDescription = stringResource(R.string.settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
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
                    .padding(horizontal = 20.dp)
                    .padding(top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // Tier 1: Listening status hero + compact health shortcut
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ListeningHeroCard(
                        running = hasNotificationPermission,
                        monitoredCount = monitoredCount,
                        localOnly = !forwardConfig.egressAllowed && !remoteActive,
                        onGrantAccess = {
                            notificationAccessLauncher.launch(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            )
                        },
                        onChooseApps = onNavigateToMonitoredApps
                    )

                    StatusShortcutRow(
                        issues = statusIssues,
                        onClick = onNavigateToStatus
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
                }

                // Tier 2: Forwarding targets overview
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(text = stringResource(R.string.forward_targets_title))
                    ForwardingOverviewCard(
                        config = forwardConfig,
                        queue = forwardQueue,
                        onClick = onNavigateToForwardSettings
                    )
                }

                // Tier 3: Recent activity & compact counters
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SectionLabel(text = stringResource(R.string.home_recent_activity_title))
                        TextButton(
                            onClick = onNavigateToAuditLog,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("home_audit_log_row")
                        ) {
                            Text(
                                text = stringResource(R.string.home_view_all),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    MetricsStrip(
                        totalCount = totalCount,
                        noiseCount = noiseCount,
                        largeFont = largeFont,
                        onOpenAuditLog = onNavigateToAuditLog
                    )

                    RecentActivityCard(
                        logs = recentLogs,
                        onClick = onNavigateToAuditLog
                    )
                }

                // Tier 4: Quiet management & data entries
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(text = stringResource(R.string.home_manage_section_title))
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
                            icon = Icons.Default.Build,
                            title = stringResource(R.string.settings_model_title),
                            summary = modelSummary,
                            iconContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            iconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            onClick = onNavigateToModelSettings,
                            modifier = Modifier.testTag("home_model_settings_row")
                        )
                        GroupDivider()
                        NavigationRow(
                            icon = ImageVector.vectorResource(R.drawable.ic_corpus_export),
                            title = stringResource(R.string.message_samples_title),
                            summary = pluralStringResource(
                                R.plurals.message_samples_home_summary,
                                messageSampleCount,
                                messageSampleCount
                            ),
                            badge = if (messageSampleCount > 0) "$messageSampleCount" else null,
                            iconContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            iconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onNavigateToMessageSamples,
                            modifier = Modifier.testTag("home_message_samples_row")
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
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = 4.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun ListeningHeroCard(
    running: Boolean,
    monitoredCount: Int,
    localOnly: Boolean,
    onGrantAccess: () -> Unit,
    onChooseApps: () -> Unit
) {
    val darkTheme = isSystemInDarkTheme()
    val activeContainer = if (darkTheme) BrandPineTealDark else BrandPineTeal
    val activeContent = if (darkTheme) Color(0xFFE6F4F3) else Color.White

    val containerColor by animateColorAsState(
        targetValue = if (running) activeContainer else MaterialTheme.colorScheme.errorContainer,
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "hero_container"
    )
    val contentColor by animateColorAsState(
        targetValue = if (running) activeContent else MaterialTheme.colorScheme.onErrorContainer,
        animationSpec = NotiClawMotion.effectsDefault(),
        label = "hero_content"
    )

    val pulseTransition = rememberInfiniteTransition(label = "guardian_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800),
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier.size(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (running) {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .graphicsLayer {
                                        scaleX = pulseScale
                                        scaleY = pulseScale
                                        alpha = pulseAlpha
                                    }
                                    .clip(CircleShape)
                                    .background(HERO_LIVE_DOT)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (running) HERO_LIVE_DOT else MaterialTheme.colorScheme.error
                                )
                        )
                    }
                    AnimatedContent(
                        targetState = running,
                        transitionSpec = { NotiClawMotion.badgePopTransform() },
                        label = "hero_status_label"
                    ) { active ->
                        Text(
                            text = stringResource(
                                if (active) R.string.home_status_running else R.string.home_status_stopped
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = contentColor.copy(alpha = 0.92f)
                        )
                    }
                }

                if (running && localOnly) {
                    Surface(
                        shape = CircleShape,
                        color = contentColor.copy(alpha = 0.14f),
                        contentColor = contentColor
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = stringResource(R.string.home_local_privacy_badge),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = when {
                        !running -> stringResource(R.string.home_status_permission_needed)
                        monitoredCount == 0 -> stringResource(R.string.home_status_no_apps_title)
                        else -> pluralStringResource(
                            R.plurals.home_status_monitoring,
                            monitoredCount,
                            monitoredCount
                        )
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = when {
                        !running -> stringResource(R.string.notification_access_desc)
                        monitoredCount == 0 -> stringResource(R.string.home_status_no_apps)
                        else -> stringResource(R.string.status_summary_ok_desc)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor.copy(alpha = 0.80f)
                )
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
                            .testTag("home_choose_apps_button"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (darkTheme) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                Color.White
                            },
                            contentColor = if (darkTheme) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                BrandPineTeal
                            }
                        )
                    ) {
                        Text(
                            text = stringResource(R.string.choose_apps),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusShortcutRow(issues: Int, onClick: () -> Unit) {
    val hasIssues = issues > 0
    val container = if (hasIssues) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val content = if (hasIssues) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val border = if (hasIssues) {
        null
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .testTag("home_status_shortcut"),
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        border = border
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (hasIssues) Icons.Default.Warning else Icons.Default.CheckCircle,
                contentDescription = null,
                tint = if (hasIssues) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = stringResource(R.string.status_title),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (hasIssues) {
                    pluralStringResource(R.plurals.status_summary_issues, issues, issues)
                } else {
                    stringResource(R.string.status_summary_ok)
                },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = content.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = content.copy(alpha = 0.65f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ForwardingOverviewCard(
    config: ForwardConfig,
    queue: ForwardQueueCounts,
    onClick: () -> Unit
) {
    val active = config.egressAllowed
    val configuredTargets = ForwardTargetType.entries.filter {
        it in config.rule.targets && config.isConfigured(it)
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .testTag("home_forward_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = if (active) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(10.dp)
                            .size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.forward_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        queue.waiting > 0 || queue.failed > 0 -> stringResource(
                            R.string.home_forward_queue_brief,
                            queue.waiting,
                            queue.failed
                        )
                        configuredTargets.isEmpty() -> stringResource(R.string.home_forward_not_configured)
                        else -> null
                    }
                    subtitle?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (queue.failed > 0) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Tag(
                    text = stringResource(if (active) R.string.status_enabled else R.string.status_disabled),
                    containerColor = if (active) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ForwardTargetType.entries.forEach { target ->
                    val ready = target in config.rule.targets && config.isConfigured(target)
                    TargetChannelPill(
                        labelRes = targetLabelRes(target),
                        active = active && ready,
                        configured = ready
                    )
                }
            }
        }
    }
}

@Composable
private fun TargetChannelPill(
    @StringRes labelRes: Int,
    active: Boolean,
    configured: Boolean
) {
    val dotColor = when {
        active -> MaterialTheme.colorScheme.primary
        configured -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val container = if (active) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val textColor = if (active || configured) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = CircleShape,
        color = container
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = stringResource(labelRes),
                style = MaterialTheme.typography.labelMedium,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MetricsStrip(
    totalCount: Int,
    noiseCount: Int,
    largeFont: Boolean,
    onOpenAuditLog: () -> Unit
) {
    if (largeFont) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_stat_processed"),
                label = stringResource(R.string.stat_processed),
                value = totalCount,
                accentColor = MaterialTheme.colorScheme.primary,
                onClick = onOpenAuditLog
            )
            StatTile(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("home_stat_filtered"),
                label = stringResource(R.string.stat_noise_filtered),
                value = noiseCount,
                accentColor = MaterialTheme.colorScheme.tertiary,
                onClick = onOpenAuditLog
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
                onClick = onOpenAuditLog
            )
            StatTile(
                modifier = Modifier
                    .weight(1f)
                    .testTag("home_stat_filtered"),
                label = stringResource(R.string.stat_noise_filtered),
                value = noiseCount,
                accentColor = MaterialTheme.colorScheme.tertiary,
                onClick = onOpenAuditLog
            )
        }
    }
}

@Composable
private fun StatTile(
    label: String,
    value: Int,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.975f else 1f,
        animationSpec = NotiClawMotion.spatialFast(),
        label = "stat_tile_scale"
    )

    Surface(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(MaterialTheme.shapes.large)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                onClick = onClick
            ),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AnimatedCountText(
                count = value,
                style = MaterialTheme.typography.headlineMedium,
                color = accentColor,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RecentActivityCard(
    logs: List<AuditLogEntity>,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .testTag("home_recent_activity_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        if (logs.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.List,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.home_recent_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                logs.forEachIndexed { index, entry ->
                    RecentActivityRow(entry = entry)
                    if (index < logs.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 60.dp, end = 16.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentActivityRow(entry: AuditLogEntity) {
    val appLabel = rememberAppLabel(entry.packageName)
    val headline = entry.title?.takeIf { it.isNotBlank() } ?: appLabel
    val preview = entry.text?.takeIf { it.isNotBlank() } ?: appLabel
    val timeText = remember(entry.timestamp) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(entry.timestamp))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(
            packageName = entry.packageName,
            appName = appLabel,
            size = 34.dp
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = headline,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = preview,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ActivityBadge(entry = entry)
        }
    }
}

@Composable
private fun ActivityBadge(entry: AuditLogEntity) {
    val (labelRes, container, content) = when {
        entry.forwardStatus == ForwardStatus.SUCCESS.name ||
            entry.forwardStatus == ForwardStatus.PARTIAL.name -> Triple(
            R.string.forward_status_sent,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer
        )
        entry.forwardStatus == ForwardStatus.FAILED.name -> Triple(
            R.string.forward_status_failed,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer
        )
        entry.verdict == Priority.HIGH.name -> Triple(
            R.string.priority_high,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer
        )
        entry.verdict == Priority.LOW.name -> Triple(
            R.string.priority_low,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant
        )
        else -> Triple(
            R.string.priority_normal,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
    Tag(
        text = stringResource(labelRes),
        containerColor = container,
        contentColor = content
    )
}

@StringRes
private fun targetLabelRes(type: ForwardTargetType): Int = when (type) {
    ForwardTargetType.BARK -> R.string.forward_target_bark
    ForwardTargetType.TELEGRAM -> R.string.forward_target_telegram
    ForwardTargetType.WEBHOOK -> R.string.forward_target_webhook
}

private const val LARGE_FONT_SCALE = 1.3f
private val HERO_LIVE_DOT = Color(0xFF5CE0C4)

private fun canPostNotifications(context: android.content.Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
