package dev.ian.noticlaw.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.graphics.drawable.toBitmap
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ai.local.ModelBackendPreference
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.privacy.PrivacyStatus
import dev.ian.noticlaw.NotiClawApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import androidx.lifecycle.viewmodel.compose.viewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val privacyStatus = remember(context) { PrivacyStatus.from(context) }
    val app = context.applicationContext as NotiClawApp
    val scope = rememberCoroutineScope()
    var activeModel by remember { mutableStateOf(app.modelManager.activeModel()) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var selectionMessage by remember { mutableStateOf<String?>(null) }
    var showAppListDisclosure by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }
    val ruleSettings by viewModel.ruleSettings.collectAsState()
    val modelBackendStatus by viewModel.modelBackendStatus.collectAsState()
    val modelBackendPreference by viewModel.modelBackendPreference.collectAsState()
    val modelTestState by viewModel.modelTestState.collectAsState()
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsState()
    val remoteTestState by viewModel.remoteTestState.collectAsState()
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importMessage = context.getString(R.string.importing_model)
                val result = withContext(Dispatchers.IO) {
                    runCatching { app.modelManager.importModel(uri) }
                }
                result.onSuccess {
                    activeModel = it
                    viewModel.resetModelTest()
                    importMessage = context.getString(R.string.model_imported_success)
                    Timber.i(
                        "event=model_imported file=%s sizeBytes=%d sha256=%s",
                        it.file.name,
                        it.sizeBytes,
                        it.sha256
                    )
                }.onFailure {
                    importMessage = it.message ?: context.getString(R.string.model_import_failed)
                    Timber.e(it, "event=model_import_failed")
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.privacy_and_ai_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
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
                .consumeWindowInsets(innerPadding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.privacy_status_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            StatusCard(
                label = stringResource(R.string.status_network_permission),
                value = stringResource(
                    if (privacyStatus.networkPermissionGranted) R.string.status_granted else R.string.status_not_granted
                )
            )
            StatusCard(
                label = stringResource(R.string.status_remote_ai),
                value = stringResource(
                    if (privacyStatus.remoteAiEnabled) R.string.status_enabled else R.string.status_disabled
                )
            )
            StatusCard(
                label = stringResource(R.string.status_telemetry),
                value = stringResource(
                    if (privacyStatus.telemetryEnabled) R.string.status_enabled else R.string.status_none
                )
            )
            StatusCard(
                label = stringResource(R.string.status_model),
                value = if (RoutingAnalyzer.isRemoteActive(remoteAiConfig)) {
                    stringResource(R.string.status_model_cloud)
                } else if (privacyStatus.modelMode == "LOCAL") {
                    stringResource(R.string.status_model_local)
                } else {
                    privacyStatus.modelMode
                }
            )
            StatusCard(
                label = stringResource(R.string.status_distribution),
                value = privacyStatus.distribution.uppercase()
            )

            Text(
                text = stringResource(R.string.local_model_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = activeModel?.let {
                    stringResource(
                        R.string.model_info_format,
                        it.file.name,
                        formatBytes(it.sizeBytes),
                        it.sha256.take(16)
                    )
                } ?: stringResource(R.string.no_model_imported),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.model_backend_status,
                    modelBackendStatus.activeBackend?.name
                        ?: stringResource(R.string.model_backend_not_selected),
                    modelBackendStatus.phase.name
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            modelBackendStatus.fallbackReason?.let { reason ->
                Text(
                    text = stringResource(R.string.model_backend_fallback, reason),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.force_cpu_title),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = stringResource(R.string.force_cpu_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = modelBackendPreference == ModelBackendPreference.CPU,
                    onCheckedChange = { forceCpu ->
                        viewModel.setModelBackendPreference(
                            if (forceCpu) ModelBackendPreference.CPU else ModelBackendPreference.AUTO
                        )
                    },
                    enabled = modelTestState !is ModelTestState.Running
                )
            }
            Button(
                onClick = {
                    modelPicker.launch(
                        arrayOf("application/octet-stream", "application/zip", "*/*")
                    )
                },
                enabled = modelTestState !is ModelTestState.Running,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (activeModel == null) {
                        stringResource(R.string.import_local_model)
                    } else {
                        stringResource(R.string.replace_local_model)
                    }
                )
            }
            importMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            OutlinedButton(
                onClick = viewModel::testLocalModel,
                enabled = activeModel != null && modelTestState !is ModelTestState.Running,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (modelTestState is ModelTestState.Running) {
                        stringResource(R.string.testing_local_model)
                    } else {
                        stringResource(R.string.test_local_model)
                    }
                )
            }
            when (val state = modelTestState) {
                ModelTestState.Idle -> Unit
                ModelTestState.Running -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = stringResource(R.string.model_test_wait_message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                is ModelTestState.Success -> {
                    val result = state.result
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.model_test_success),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(
                                    R.string.model_test_backend,
                                    result.warmRun.backendName
                                        ?: stringResource(R.string.model_backend_not_selected)
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            result.coldRun.backendFallbackReason?.let { reason ->
                                Text(
                                    text = stringResource(
                                        R.string.model_backend_fallback,
                                        reason
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.model_test_cold_result,
                                    formatDuration(result.coldRun.durationMillis),
                                    stringResource(
                                        if (result.coldRunWithinBudget) {
                                            R.string.model_test_within_budget
                                        } else {
                                            R.string.model_test_over_budget
                                        }
                                    )
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = stringResource(
                                    R.string.model_test_warm_result,
                                    formatDuration(result.warmRun.durationMillis),
                                    stringResource(
                                        if (result.warmRunWithinBudget) {
                                            R.string.model_test_within_budget
                                        } else {
                                            R.string.model_test_over_budget
                                        }
                                    )
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = stringResource(
                                    R.string.model_test_parsed_result,
                                    result.warmRun.parsedResult.priority.name,
                                    result.warmRun.parsedResult.confidence
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = stringResource(R.string.model_test_output),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = result.warmRun.responsePreview,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                is ModelTestState.Failure -> {
                    Text(
                        text = stringResource(R.string.model_test_failed, state.reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (BuildConfig.REMOTE_AI_ENABLED) {
                var baseUrlInput by remember { mutableStateOf(remoteAiConfig.baseUrl) }
                var apiKeyInput by remember { mutableStateOf(remoteAiConfig.apiKey) }
                var modelInput by remember { mutableStateOf(remoteAiConfig.model) }
                var remoteSavedMessage by remember { mutableStateOf<String?>(null) }

                Text(
                    text = stringResource(R.string.remote_ai_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.remote_ai_disclosure),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.remote_ai_enable))
                    Switch(
                        checked = remoteAiConfig.enabled,
                        onCheckedChange = { enabled ->
                            viewModel.saveRemoteAiConfig(
                                remoteAiConfig.copy(enabled = enabled)
                            )
                        }
                    )
                }
                OutlinedTextField(
                    value = baseUrlInput,
                    onValueChange = {
                        baseUrlInput = it
                        remoteSavedMessage = null
                    },
                    label = { Text(stringResource(R.string.remote_ai_base_url_label)) },
                    placeholder = { Text(stringResource(R.string.remote_ai_base_url_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = {
                        apiKeyInput = it
                        remoteSavedMessage = null
                    },
                    label = { Text(stringResource(R.string.remote_ai_api_key_label)) },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = stringResource(R.string.remote_ai_key_storage_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = modelInput,
                    onValueChange = {
                        modelInput = it
                        remoteSavedMessage = null
                    },
                    label = { Text(stringResource(R.string.remote_ai_model_label)) },
                    placeholder = { Text(stringResource(R.string.remote_ai_model_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        viewModel.saveRemoteAiConfig(
                            remoteAiConfig.copy(
                                baseUrl = baseUrlInput,
                                apiKey = apiKeyInput,
                                model = modelInput
                            )
                        )
                        viewModel.resetRemoteTest()
                        remoteSavedMessage = context.getString(R.string.remote_ai_saved)
                    },
                    enabled = remoteTestState !is RemoteTestState.Running,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.remote_ai_save))
                }
                remoteSavedMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                OutlinedButton(
                    onClick = viewModel::testRemoteModel,
                    enabled = remoteAiConfig.isUsable &&
                        remoteTestState !is RemoteTestState.Running,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (remoteTestState is RemoteTestState.Running) {
                            stringResource(R.string.remote_ai_testing)
                        } else {
                            stringResource(R.string.remote_ai_test)
                        }
                    )
                }
                when (val state = remoteTestState) {
                    RemoteTestState.Idle -> Unit
                    RemoteTestState.Running -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            Text(
                                text = stringResource(R.string.remote_ai_testing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    is RemoteTestState.Success -> {
                        Text(
                            text = stringResource(
                                R.string.remote_ai_test_success,
                                formatDuration(state.durationMillis),
                                state.replyPreview
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    is RemoteTestState.Failure -> {
                        Text(
                            text = stringResource(R.string.remote_ai_test_failed, state.reason),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.monitored_apps_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(
                    R.string.apps_selected_count,
                    ruleSettings.monitoredCount,
                    ruleSettings.maximumApps
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    selectionMessage = null
                    showAppListDisclosure = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.choose_apps))
            }
            selectionMessage?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (ruleSettings.apps.isEmpty()) {
                Text(
                    text = stringResource(R.string.no_apps_configured),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            ruleSettings.apps.forEach { appRule ->
                AppRuleCard(
                    state = appRule,
                    onMonitoredChange = {
                        val accepted = viewModel.setMonitored(appRule.packageName, it)
                        if (!accepted) {
                            importMessage = context.getString(
                                R.string.free_tier_limit_format,
                                ruleSettings.maximumApps
                            )
                        }
                    },
                    onSaveRule = { viewModel.saveRule(appRule.packageName, it) }
                )
            }

            Text(
                text = stringResource(R.string.privacy_disclaimer),
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showAppListDisclosure) {
        AlertDialog(
            onDismissRequest = { showAppListDisclosure = false },
            title = { Text(stringResource(R.string.app_list_disclosure_title)) },
            text = { Text(stringResource(R.string.app_list_disclosure_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAppListDisclosure = false
                        showAppPicker = true
                        viewModel.loadLaunchableApps()
                    }
                ) {
                    Text(stringResource(R.string.continue_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAppListDisclosure = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    if (showAppPicker) {
        AppPickerDialog(
            state = ruleSettings,
            onDismiss = { showAppPicker = false },
            onMonitoredChange = { packageName, monitored ->
                val accepted = viewModel.setMonitored(packageName, monitored)
                if (!accepted) {
                    selectionMessage = context.getString(
                        R.string.free_tier_limit_format,
                        ruleSettings.maximumApps
                    )
                }
                accepted
            }
        )
    }
}

@Composable
private fun AppRuleCard(
    state: AppRuleUiState,
    onMonitoredChange: (Boolean) -> Unit,
    onSaveRule: (String) -> Unit
) {
    var rule by remember(state.packageName, state.semanticRule) {
        mutableStateOf(state.semanticRule)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AppIcon(
                    packageName = state.packageName,
                    appName = state.appName
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = state.appName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    if (state.appName != state.packageName) {
                        Text(
                            text = state.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (state.capturedCount > 0) {
                            stringResource(R.string.captured_count, state.capturedCount)
                        } else {
                            stringResource(R.string.no_notifications_captured)
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Switch(
                    checked = state.monitored,
                    onCheckedChange = onMonitoredChange
                )
            }
            if (state.monitored) {
                OutlinedTextField(
                    value = rule,
                    onValueChange = { rule = it },
                    label = { Text(stringResource(R.string.rule_label)) },
                    placeholder = { Text(stringResource(R.string.rule_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                Button(
                    onClick = { onSaveRule(rule) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.save_rule))
                }
            }
        }
    }
}

@Composable
private fun AppPickerDialog(
    state: RuleSettingsUiState,
    onDismiss: () -> Unit,
    onMonitoredChange: (String, Boolean) -> Boolean
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var selectionError by remember { mutableStateOf<String?>(null) }
    val filteredApps = remember(state.availableApps, searchQuery) {
        val query = searchQuery.trim()
        if (query.isBlank()) {
            state.availableApps
        } else {
            state.availableApps.filter {
                it.appName.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp),
            shape = MaterialTheme.shapes.extraLarge,
            tonalElevation = 6.dp
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.choose_apps),
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = stringResource(R.string.app_list_local_only),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text(stringResource(R.string.search_apps)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                selectionError?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (state.isAppListLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                } else if (filteredApps.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (searchQuery.isBlank()) {
                                R.string.no_apps_available
                            } else {
                                R.string.no_apps_match_search
                            }
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                } else {
                    LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                        items(
                            items = filteredApps,
                            key = AppRuleUiState::packageName
                        ) { appRule ->
                            AppPickerRow(
                                state = appRule,
                                onMonitoredChange = {
                                    val accepted = onMonitoredChange(appRule.packageName, it)
                                    selectionError = if (accepted) {
                                        null
                                    } else {
                                        context.getString(
                                            R.string.free_tier_limit_format,
                                            state.maximumApps
                                        )
                                    }
                                }
                            )
                            HorizontalDivider()
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.done))
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    state: AppRuleUiState,
    onMonitoredChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(
            packageName = state.packageName,
            appName = state.appName
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = state.appName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = state.packageName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Checkbox(
            checked = state.monitored,
            onCheckedChange = onMonitoredChange
        )
    }
}

@Composable
private fun AppIcon(
    packageName: String,
    appName: String
) {
    val context = LocalContext.current
    val icon = remember(packageName) {
        runCatching {
            context.packageManager.getApplicationIcon(packageName)
                .toBitmap(width = 96, height = 96)
                .asImageBitmap()
        }.getOrNull()
    }
    if (icon != null) {
        Image(
            bitmap = icon,
            contentDescription = null,
            modifier = Modifier.size(40.dp)
        )
    } else {
        Surface(
            modifier = Modifier.size(40.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Text(
                text = appName.take(1).uppercase(),
                modifier = Modifier.padding(10.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val mib = bytes / (1024.0 * 1024.0)
    return "%.1f MiB".format(mib)
}

private fun formatDuration(durationMillis: Long): String =
    "%.2f s".format(durationMillis / 1_000.0)

@Composable
private fun StatusCard(label: String, value: String) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
