package dev.ian.noticlaw.ui.settings

import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ai.local.LocalModelInfo
import dev.ian.noticlaw.ai.local.ModelBackendPreference
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.privacy.PrivacyStatus
import dev.ian.noticlaw.ui.components.AppIcon
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.NavigationGroup
import dev.ian.noticlaw.ui.components.NavigationRow
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.onboarding.OnboardingStore
import dev.ian.noticlaw.ui.onboarding.PermissionGuide
import dev.ian.noticlaw.ui.onboarding.PermissionStatusReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

private enum class SettingsPage(@param:StringRes val titleRes: Int) {
    APPS(R.string.monitored_apps_title),
    MODEL(R.string.settings_model_title),
    FORWARD(R.string.forward_section_title),
    PRIVACY(R.string.settings_privacy_title)
}

private val isDevBuild = BuildConfig.DISTRIBUTION == "dev"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenPermissions: () -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val app = context.applicationContext as NotiClawApp
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var activeModel by remember { mutableStateOf(app.modelManager.activeModel()) }
    val ruleSettings by viewModel.ruleSettings.collectAsState()
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsState()
    val forwardConfig by viewModel.forwardConfig.collectAsState()
    val forwardTestState by viewModel.forwardTestState.collectAsState()
    val remoteActive = RoutingAnalyzer.isRemoteActive(remoteAiConfig)
    val permissionProgress = remember(context) { permissionProgress(context) }

    BackHandler(enabled = page != null) { page = null }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(page?.titleRes ?: R.string.settings))
                },
                navigationIcon = {
                    IconButton(onClick = { if (page != null) page = null else onBack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        AnimatedContent(
            targetState = page,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "settings_page"
        ) { current ->
            when (current) {
                null -> SettingsHub(
                    monitoredSummary = stringResource(
                        R.string.apps_selected_count,
                        ruleSettings.monitoredCount,
                        ruleSettings.maximumApps
                    ),
                    modelSummary = when {
                        remoteActive -> stringResource(R.string.status_model_cloud)
                        else -> activeModel?.file?.name
                            ?: stringResource(R.string.settings_model_none)
                    },
                    forwardSummary = stringResource(
                        if (forwardConfig.enabled) R.string.status_enabled else R.string.status_disabled
                    ),
                    privacySummary = stringResource(
                        if (forwardConfig.enabled || remoteActive) {
                            R.string.settings_privacy_egress_on
                        } else {
                            R.string.settings_privacy_local
                        }
                    ),
                    permissionsSummary = stringResource(
                        R.string.settings_permissions_summary,
                        permissionProgress.first,
                        permissionProgress.second
                    ),
                    onOpen = { page = it },
                    onOpenPermissions = onOpenPermissions
                )
                SettingsPage.APPS -> AppsPage(
                    ruleSettings = ruleSettings,
                    viewModel = viewModel
                )
                SettingsPage.MODEL -> ModelPage(
                    activeModel = activeModel,
                    onModelImported = { activeModel = it },
                    viewModel = viewModel
                )
                SettingsPage.FORWARD -> SettingsPageColumn {
                    ForwardSettingsSection(
                        config = forwardConfig,
                        testState = forwardTestState,
                        onSave = viewModel::saveForwardConfig,
                        onTest = viewModel::testForward
                    )
                }
                SettingsPage.PRIVACY -> PrivacyPage(
                    remoteActive = remoteActive,
                    forwardingEnabled = forwardConfig.enabled
                )
            }
        }
    }
}

@Composable
internal fun SettingsPageColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        content = content
    )
}

@Composable
private fun SettingsHub(
    monitoredSummary: String,
    modelSummary: String,
    forwardSummary: String,
    privacySummary: String,
    permissionsSummary: String,
    onOpen: (SettingsPage) -> Unit,
    onOpenPermissions: () -> Unit
) {
    SettingsPageColumn {
        NavigationGroup {
            NavigationRow(
                icon = ImageVector.vectorResource(R.drawable.ic_shield_check),
                title = stringResource(R.string.settings_permissions_title),
                summary = permissionsSummary,
                onClick = onOpenPermissions
            )
        }
        NavigationGroup {
            NavigationRow(
                icon = Icons.Default.Notifications,
                title = stringResource(SettingsPage.APPS.titleRes),
                summary = monitoredSummary,
                onClick = { onOpen(SettingsPage.APPS) }
            )
            GroupDivider()
            NavigationRow(
                icon = Icons.Default.Build,
                title = stringResource(SettingsPage.MODEL.titleRes),
                summary = modelSummary,
                onClick = { onOpen(SettingsPage.MODEL) }
            )
            GroupDivider()
            NavigationRow(
                icon = Icons.AutoMirrored.Filled.Send,
                title = stringResource(SettingsPage.FORWARD.titleRes),
                summary = forwardSummary,
                onClick = { onOpen(SettingsPage.FORWARD) }
            )
        }
        NavigationGroup {
            NavigationRow(
                icon = Icons.Default.Lock,
                title = stringResource(SettingsPage.PRIVACY.titleRes),
                summary = privacySummary,
                onClick = { onOpen(SettingsPage.PRIVACY) }
            )
        }
        HintText(
            text = stringResource(
                R.string.settings_version,
                if (isDevBuild) "${BuildConfig.VERSION_NAME} (dev)" else BuildConfig.VERSION_NAME
            ),
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.outline
        )
    }
}

/** Satisfied and total permission onboarding steps. */
private fun permissionProgress(context: Context): Pair<Int, Int> {
    val steps = PermissionGuide.applicableSteps(Build.VERSION.SDK_INT)
    val satisfied = PermissionGuide.satisfiedCount(
        steps,
        PermissionStatusReader.granted(context),
        OnboardingStore(context.applicationContext).acknowledged()
    )
    return satisfied to steps.size
}

// ── Monitored apps ──────────────────────────────────────────

@Composable
private fun AppsPage(
    ruleSettings: RuleSettingsUiState,
    viewModel: SettingsViewModel
) {
    val context = LocalContext.current
    var limitMessage by remember { mutableStateOf<String?>(null) }
    var showAppListDisclosure by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }
    val limitText = context.getString(R.string.free_tier_limit_format, ruleSettings.maximumApps)

    SettingsPageColumn {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(
                    R.string.apps_selected_count,
                    ruleSettings.monitoredCount,
                    ruleSettings.maximumApps
                ),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(
                onClick = {
                    limitMessage = null
                    showAppListDisclosure = true
                }
            ) {
                Text(stringResource(R.string.choose_apps))
            }
        }
        limitMessage?.let { HintText(it, color = MaterialTheme.colorScheme.error) }
        if (ruleSettings.apps.isEmpty()) {
            HintText(
                text = stringResource(R.string.no_apps_configured),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp)
            )
        }
        ruleSettings.apps.forEach { appRule ->
            AppRuleCard(
                state = appRule,
                onMonitoredChange = {
                    val accepted = viewModel.setMonitored(appRule.packageName, it)
                    limitMessage = if (accepted) null else limitText
                },
                onSaveRule = { viewModel.saveRule(appRule.packageName, it) }
            )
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
                viewModel.setMonitored(packageName, monitored)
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
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AppIcon(packageName = state.packageName, appName = state.appName)
            Text(
                text = state.appName,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Switch(checked = state.monitored, onCheckedChange = onMonitoredChange)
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
            if (rule != state.semanticRule) {
                TextButton(
                    onClick = { onSaveRule(rule) },
                    modifier = Modifier.align(Alignment.End)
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
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text(stringResource(R.string.search_apps)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                selectionError?.let { HintText(it, color = MaterialTheme.colorScheme.error) }
                if (state.isAppListLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(32.dp)
                            .align(Alignment.CenterHorizontally)
                    )
                } else if (filteredApps.isEmpty()) {
                    HintText(
                        stringResource(
                            if (searchQuery.isBlank()) {
                                R.string.no_apps_available
                            } else {
                                R.string.no_apps_match_search
                            }
                        )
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
                        }
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(stringResource(R.string.done))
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
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AppIcon(packageName = state.packageName, appName = state.appName, size = 36.dp)
        Text(
            text = state.appName,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Checkbox(checked = state.monitored, onCheckedChange = onMonitoredChange)
    }
}

// ── AI model ────────────────────────────────────────────────

@Composable
private fun ModelPage(
    activeModel: LocalModelInfo?,
    onModelImported: (LocalModelInfo) -> Unit,
    viewModel: SettingsViewModel
) {
    val context = LocalContext.current
    val app = context.applicationContext as NotiClawApp
    val scope = rememberCoroutineScope()
    var importMessage by remember { mutableStateOf<String?>(null) }
    val modelBackendStatus by viewModel.modelBackendStatus.collectAsState()
    val modelBackendPreference by viewModel.modelBackendPreference.collectAsState()
    val modelTestState by viewModel.modelTestState.collectAsState()
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importMessage = context.getString(R.string.importing_model)
                val result = withContext(Dispatchers.IO) {
                    runCatching { app.modelManager.importModel(uri) }
                }
                result.onSuccess {
                    onModelImported(it)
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
    val testRunning = modelTestState is ModelTestState.Running

    SettingsPageColumn {
        SectionCard(title = stringResource(R.string.local_model_title)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = activeModel?.file?.name ?: stringResource(R.string.settings_model_none),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                HintText(
                    activeModel?.let { formatBytes(it.sizeBytes) }
                        ?: stringResource(R.string.no_model_imported)
                )
                if (isDevBuild) {
                    activeModel?.let {
                        HintText(
                            text = "SHA-256 ${it.sha256.take(16)}…",
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                    HintText(
                        text = stringResource(
                            R.string.model_backend_status,
                            modelBackendStatus.activeBackend?.name
                                ?: stringResource(R.string.model_backend_not_selected),
                            modelBackendStatus.phase.name
                        ),
                        color = MaterialTheme.colorScheme.outline
                    )
                    modelBackendStatus.fallbackReason?.let { reason ->
                        HintText(
                            text = stringResource(R.string.model_backend_fallback, reason),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        modelPicker.launch(
                            arrayOf("application/octet-stream", "application/zip", "*/*")
                        )
                    },
                    enabled = !testRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        stringResource(
                            if (activeModel == null) R.string.import_local_model else R.string.replace_local_model
                        )
                    )
                }
                OutlinedButton(
                    onClick = viewModel::testLocalModel,
                    enabled = activeModel != null && !testRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.test_local_model))
                }
            }
            importMessage?.let { HintText(it, color = MaterialTheme.colorScheme.primary) }
            ModelTestResult(modelTestState)
        }

        SectionCard {
            SwitchRow(
                title = stringResource(R.string.force_cpu_title),
                description = stringResource(R.string.force_cpu_description),
                checked = modelBackendPreference == ModelBackendPreference.CPU,
                onCheckedChange = { forceCpu ->
                    viewModel.setModelBackendPreference(
                        if (forceCpu) ModelBackendPreference.CPU else ModelBackendPreference.AUTO
                    )
                },
                enabled = !testRunning
            )
        }

        if (BuildConfig.REMOTE_AI_ENABLED) {
            RemoteModelSection(viewModel)
        }
    }
}

@Composable
private fun ModelTestResult(state: ModelTestState) {
    when (state) {
        ModelTestState.Idle -> Unit
        ModelTestState.Running -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            HintText(stringResource(R.string.model_test_wait_message))
        }
        is ModelTestState.Success -> {
            val result = state.result
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                HintText(
                    text = stringResource(
                        R.string.model_test_ok,
                        formatDuration(result.warmRun.durationMillis)
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
                if (isDevBuild) {
                    HintText(
                        stringResource(
                            R.string.model_test_backend,
                            result.warmRun.backendName
                                ?: stringResource(R.string.model_backend_not_selected)
                        )
                    )
                    result.coldRun.backendFallbackReason?.let { reason ->
                        HintText(
                            text = stringResource(R.string.model_backend_fallback, reason),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    HintText(
                        stringResource(
                            R.string.model_test_cold_result,
                            formatDuration(result.coldRun.durationMillis),
                            stringResource(
                                if (result.coldRunWithinBudget) {
                                    R.string.model_test_within_budget
                                } else {
                                    R.string.model_test_over_budget
                                }
                            )
                        )
                    )
                    HintText(
                        stringResource(
                            R.string.model_test_warm_result,
                            formatDuration(result.warmRun.durationMillis),
                            stringResource(
                                if (result.warmRunWithinBudget) {
                                    R.string.model_test_within_budget
                                } else {
                                    R.string.model_test_over_budget
                                }
                            )
                        )
                    )
                    HintText(
                        stringResource(
                            R.string.model_test_parsed_result,
                            result.warmRun.parsedResult.priority.name,
                            result.warmRun.parsedResult.confidence
                        )
                    )
                    HintText(
                        text = result.warmRun.responsePreview,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
        }
        is ModelTestState.Failure -> HintText(
            text = stringResource(R.string.model_test_failed, state.reason),
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun RemoteModelSection(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsState()
    val remoteTestState by viewModel.remoteTestState.collectAsState()
    var baseUrlInput by remember { mutableStateOf(remoteAiConfig.baseUrl) }
    var apiKeyInput by remember { mutableStateOf(remoteAiConfig.apiKey) }
    var modelInput by remember { mutableStateOf(remoteAiConfig.model) }
    var remoteSavedMessage by remember { mutableStateOf<String?>(null) }
    val testRunning = remoteTestState is RemoteTestState.Running

    SectionCard(title = stringResource(R.string.remote_ai_section_title)) {
        SwitchRow(
            title = stringResource(R.string.remote_ai_enable),
            description = stringResource(R.string.remote_ai_disclosure),
            checked = remoteAiConfig.enabled,
            onCheckedChange = { enabled ->
                viewModel.saveRemoteAiConfig(remoteAiConfig.copy(enabled = enabled))
            }
        )
        if (remoteAiConfig.enabled) {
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
                supportingText = { Text(stringResource(R.string.remote_ai_key_storage_hint)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                    enabled = !testRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.remote_ai_save))
                }
                OutlinedButton(
                    onClick = viewModel::testRemoteModel,
                    enabled = remoteAiConfig.isUsable && !testRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        stringResource(
                            if (testRunning) R.string.remote_ai_testing else R.string.remote_ai_test
                        )
                    )
                }
            }
            remoteSavedMessage?.let { HintText(it, color = MaterialTheme.colorScheme.primary) }
            when (val state = remoteTestState) {
                RemoteTestState.Idle, RemoteTestState.Running -> Unit
                is RemoteTestState.Success -> HintText(
                    text = stringResource(
                        R.string.remote_ai_test_success,
                        formatDuration(state.durationMillis),
                        state.replyPreview
                    ),
                    color = MaterialTheme.colorScheme.primary
                )
                is RemoteTestState.Failure -> HintText(
                    text = stringResource(R.string.remote_ai_test_failed, state.reason),
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

// ── Privacy ─────────────────────────────────────────────────

@Composable
private fun PrivacyPage(
    remoteActive: Boolean,
    forwardingEnabled: Boolean
) {
    val context = LocalContext.current
    val privacyStatus = remember(context) { PrivacyStatus.from(context) }

    SettingsPageColumn {
        SectionCard {
            StatusRow(
                label = stringResource(R.string.status_model),
                value = stringResource(
                    if (remoteActive) R.string.status_model_cloud else R.string.status_model_local
                )
            )
            StatusRow(
                label = stringResource(R.string.forward_section_title),
                value = stringResource(
                    if (forwardingEnabled) R.string.status_enabled else R.string.status_disabled
                )
            )
            StatusRow(
                label = stringResource(R.string.status_telemetry),
                value = stringResource(
                    if (privacyStatus.telemetryEnabled) R.string.status_enabled else R.string.status_none
                )
            )
            StatusRow(
                label = stringResource(R.string.status_network_permission),
                value = stringResource(
                    if (privacyStatus.networkPermissionGranted) {
                        R.string.status_granted
                    } else {
                        R.string.status_not_granted
                    }
                )
            )
            if (isDevBuild) {
                StatusRow(
                    label = stringResource(R.string.status_distribution),
                    value = privacyStatus.distribution
                )
            }
        }
        HintText(
            text = stringResource(R.string.privacy_disclaimer),
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End
        )
    }
}

private fun formatBytes(bytes: Long): String {
    val mib = bytes / (1024.0 * 1024.0)
    return if (mib >= 1024) "%.2f GB".format(mib / 1024) else "%.1f MB".format(mib)
}

private fun formatDuration(durationMillis: Long): String =
    "%.1f s".format(durationMillis / 1_000.0)
