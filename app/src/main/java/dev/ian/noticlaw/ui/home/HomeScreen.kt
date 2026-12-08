package dev.ian.noticlaw.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.NavigationGroup
import dev.ian.noticlaw.ui.components.NavigationRow
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.utils.PermissionUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onNavigateToSettings: () -> Unit,
    onNavigateToAuditLog: () -> Unit,
    onNavigateToCorpus: () -> Unit,
    viewModel: HomeViewModel = viewModel()
) {
    val totalCount by viewModel.totalCount.collectAsState(initial = 0)
    val noiseCount by viewModel.noiseCount.collectAsState(initial = 0)
    val corpusCount by viewModel.corpusCount.collectAsState(initial = 0)
    val monitoredCount by viewModel.monitoredCount.collectAsState(initial = 0)
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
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
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.home_title)) },
                actions = {
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = stringResource(R.string.settings)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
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
                onChooseApps = onNavigateToSettings
            )

            if (!canPostNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                SectionCard {
                    Text(
                        text = stringResource(R.string.post_notification_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    HintText(stringResource(R.string.post_notification_desc))
                    TextButton(
                        onClick = {
                            notificationPermissionLauncher.launch(
                                Manifest.permission.POST_NOTIFICATIONS
                            )
                        },
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text(stringResource(R.string.post_notification_button))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                StatTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.stat_processed),
                    value = totalCount
                )
                StatTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.stat_noise_filtered),
                    value = noiseCount
                )
            }

            NavigationGroup {
                NavigationRow(
                    icon = Icons.AutoMirrored.Filled.List,
                    title = stringResource(R.string.audit_log_title),
                    summary = stringResource(R.string.audit_log_summary),
                    onClick = onNavigateToAuditLog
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
                    onClick = onNavigateToCorpus
                )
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
    val containerColor = if (running) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = if (running) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = containerColor,
        contentColor = contentColor
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (running) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                        color = contentColor.copy(alpha = 0.8f)
                    )
                }
            }
            if (!running) {
                Button(onClick = onGrantAccess, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.grant_permission))
                }
            } else if (monitoredCount == 0) {
                Button(onClick = onChooseApps, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.choose_apps))
                }
            }
        }
    }
}

@Composable
private fun StatTile(
    modifier: Modifier = Modifier,
    label: String,
    value: Int
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "$value",
                style = MaterialTheme.typography.headlineMedium,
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
