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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumTopAppBar
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ai.local.LocalModelInfo
import dev.ian.noticlaw.ai.local.ModelBackendPreference
import dev.ian.noticlaw.ai.local.ModelDisplayNameParser
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.privacy.PrivacyStatus
import dev.ian.noticlaw.ui.components.AppIcon
import dev.ian.noticlaw.ui.components.ExpandableSection
import dev.ian.noticlaw.ui.components.GroupDivider
import dev.ian.noticlaw.ui.components.HintText
import dev.ian.noticlaw.ui.components.NavigationGroup
import dev.ian.noticlaw.ui.components.NavigationRow
import dev.ian.noticlaw.ui.components.SectionCard
import dev.ian.noticlaw.ui.components.SwitchRow
import dev.ian.noticlaw.ui.components.Tag
import dev.ian.noticlaw.ui.onboarding.OnboardingStore
import dev.ian.noticlaw.ui.onboarding.PermissionGuide
import dev.ian.noticlaw.ui.onboarding.PermissionStatusReader
import dev.ian.noticlaw.ui.theme.NotiClawMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

private enum class SettingsPage(
    val key: String,
    @param:StringRes val titleRes: Int
) {
    APPS("apps", R.string.monitored_apps_title),
    MODEL("model", R.string.settings_model_title),
    FORWARD("forward", R.string.forward_section_title),
    EAR_BRIEFING("ear_briefing", R.string.ear_briefing_title),
    PLUGINS("plugins", R.string.settings_plugins_title),
    PRIVACY("privacy", R.string.settings_privacy_title);

    companion object {
        fun fromKey(key: String?): SettingsPage? = entries.firstOrNull { it.key == key }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenPermissions: () -> Unit,
    initialPageKey: String? = null,
    viewModel: SettingsViewModel = viewModel()
) {
    val context = LocalContext.current
    val app = context.applicationContext as NotiClawApp
    val initialPage = remember(initialPageKey) { SettingsPage.fromKey(initialPageKey) }
    var page by rememberSaveable { mutableStateOf(initialPage) }
    var activeModel by remember { mutableStateOf<LocalModelInfo?>(null) }
    LaunchedEffect(app) {
        // Off the main thread: reading the model file metadata must never stall navigation.
        activeModel = withContext(Dispatchers.IO) { app.modelManager.activeModel() }
    }
    val ruleSettings by viewModel.ruleSettings.collectAsStateWithLifecycle()
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsStateWithLifecycle()
    val forwardConfig by viewModel.forwardConfig.collectAsStateWithLifecycle()
    val forwardTestState by viewModel.forwardTestState.collectAsStateWithLifecycle()
    val earBriefingConfig by viewModel.earBriefingConfig.collectAsStateWithLifecycle()
    val earLearningBudget by viewModel.earLearningBudget.collectAsStateWithLifecycle()
    val todayLearnedCount by viewModel.todayLearnedCount.collectAsStateWithLifecycle()
    val cloudflareRelayConfig by viewModel.cloudflareRelayConfig.collectAsStateWithLifecycle()
    val cloudflareTestState by viewModel.cloudflareTestState.collectAsStateWithLifecycle()
    val eveningReviewExportState by viewModel.eveningReviewExportState.collectAsStateWithLifecycle()
    val headphoneState by viewModel.headphoneState.collectAsStateWithLifecycle()
    val earTtsStatus by viewModel.earTtsStatus.collectAsStateWithLifecycle()
    val earTtsPackStates by viewModel.earTtsPackStates.collectAsStateWithLifecycle()
    val earTtsTestState by viewModel.earTtsTestState.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val enabledPluginCount = remember(plugins) { plugins.count { it.enabled } }
    val remoteActive = RoutingAnalyzer.isRemoteActive(remoteAiConfig)
    val permissionProgress = remember(context) { permissionProgress(context) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    val canReturnToHub = page != null && initialPage == null
    BackHandler(enabled = canReturnToHub) { page = null }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            MediumTopAppBar(
                title = {
                    AnimatedContent(
                        targetState = page?.titleRes ?: R.string.settings,
                        transitionSpec = {
                            fadeIn(NotiClawMotion.effectsDefault()) togetherWith
                                fadeOut(NotiClawMotion.effectsFast())
                        },
                        label = "settings_title"
                    ) { titleRes ->
                        Text(stringResource(titleRes))
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = { if (canReturnToHub) page = null else onBack() },
                        modifier = Modifier.testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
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
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            AnimatedContent(
                targetState = page,
                modifier = Modifier
                    .widthIn(max = 680.dp)
                    .fillMaxSize(),
                transitionSpec = {
                    val enteringSubPage = targetState != null && initialState == null
                    NotiClawMotion.sharedAxisXTransform(forward = enteringSubPage)
                },
                label = "settings_page"
            ) { current ->
                when (current) {
                    null -> SettingsHub(
                        monitoredSummary = stringResource(
                            R.string.apps_selected_count,
                            ruleSettings.monitoredCount
                        ),
                        modelSummary = when {
                            remoteActive -> stringResource(R.string.status_model_cloud)
                            activeModel != null -> ModelDisplayNameParser.formatSummary(
                                info = activeModel!!,
                                fallbackLabel = stringResource(R.string.local_model_title)
                            )
                            else -> stringResource(R.string.settings_model_none)
                        },
                        forwardSummary = stringResource(
                            if (forwardConfig.enabled) R.string.status_enabled else R.string.status_disabled
                        ),
                        earBriefingSummary = stringResource(
                            if (earBriefingConfig.enabled) R.string.status_enabled else R.string.status_disabled
                        ),
                        pluginsSummary = stringResource(
                            R.string.settings_plugins_summary,
                            enabledPluginCount,
                            plugins.size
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
                    SettingsPage.EAR_BRIEFING -> SettingsPageColumn {
                        EarBriefingSettingsSection(
                            config = earBriefingConfig,
                            learningBudget = earLearningBudget,
                            todayLearnedCount = todayLearnedCount,
                            cloudflareConfig = cloudflareRelayConfig,
                            cloudflareTestState = cloudflareTestState,
                            eveningReviewExportState = eveningReviewExportState,
                            headphoneState = headphoneState,
                            ttsStatus = earTtsStatus,
                            ttsPackStates = earTtsPackStates,
                            ttsTestState = earTtsTestState,
                            remoteAiActive = remoteActive,
                            onToggleEnabled = viewModel::setEarBriefingEnabled,
                            onUpdateConfig = viewModel::updateEarBriefingConfig,
                            onResetTemplateFamiliarity = viewModel::resetEarTemplateFamiliarity,
                            onSaveCloudflareConfig = viewModel::saveCloudflareRelayConfig,
                            onTestCloudflareRelay = viewModel::testCloudflareRelay,
                            onExportEveningReview = viewModel::exportEveningReview,
                            suggestedEveningReviewFileName = viewModel::suggestedEveningReviewFileName,
                            onTrustBluetoothDevice = viewModel::addTrustedBluetoothDevice,
                            onRemoveTrustedBluetoothDevice = viewModel::removeTrustedBluetoothDevice,
                            onRefreshDevicesAndTts = viewModel::refreshEarBriefingStatus,
                            onTestTts = viewModel::testEarBriefingTts,
                            onDownloadTtsPack = viewModel::downloadTtsVoicePack,
                            onPauseTtsPack = viewModel::pauseTtsVoicePackDownload,
                            onCancelTtsPack = viewModel::cancelTtsVoicePackDownload,
                            onImportTtsPack = viewModel::importTtsVoicePack,
                            onDeleteTtsPack = viewModel::deleteTtsVoicePack
                        )
                    }
                    SettingsPage.PLUGINS -> SettingsPageColumn {
                        PluginSettingsSection(
                            plugins = plugins,
                            onTogglePlugin = viewModel::setPluginEnabled,
                            onMovePlugin = viewModel::movePlugin,
                            onResetDefaults = viewModel::resetPluginDefaults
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
}

@Composable
internal fun SettingsPageColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        content = content
    )
}

@Composable
private fun SettingsHub(
    monitoredSummary: String,
    modelSummary: String,
    forwardSummary: String,
    earBriefingSummary: String,
    pluginsSummary: String,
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
                iconContainerColor = MaterialTheme.colorScheme.primaryContainer,
                iconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = onOpenPermissions,
                modifier = Modifier.testTag("settings_permissions_row")
            )
        }
        NavigationGroup {
            NavigationRow(
                icon = Icons.Default.Notifications,
                title = stringResource(SettingsPage.APPS.titleRes),
                summary = monitoredSummary,
                onClick = { onOpen(SettingsPage.APPS) },
                modifier = Modifier.testTag("settings_apps_row")
            )
            GroupDivider()
            NavigationRow(
                icon = Icons.Default.Build,
                title = stringResource(SettingsPage.MODEL.titleRes),
                summary = modelSummary,
                onClick = { onOpen(SettingsPage.MODEL) },
                modifier = Modifier.testTag("settings_model_row")
            )
            GroupDivider()
            NavigationRow(
                icon = Icons.AutoMirrored.Filled.Send,
                title = stringResource(SettingsPage.FORWARD.titleRes),
                summary = forwardSummary,
                onClick = { onOpen(SettingsPage.FORWARD) },
                modifier = Modifier.testTag("settings_forward_row")
            )
            GroupDivider()
            NavigationRow(
                icon = ImageVector.vectorResource(R.drawable.ic_headphones),
                title = stringResource(SettingsPage.EAR_BRIEFING.titleRes),
                summary = earBriefingSummary,
                onClick = { onOpen(SettingsPage.EAR_BRIEFING) },
                modifier = Modifier.testTag("settings_ear_briefing_row")
            )
            GroupDivider()
            NavigationRow(
                icon = Icons.Default.Settings,
                title = stringResource(SettingsPage.PLUGINS.titleRes),
                summary = pluginsSummary,
                onClick = { onOpen(SettingsPage.PLUGINS) },
                modifier = Modifier.testTag("settings_plugins_row")
            )
        }
        NavigationGroup {
            NavigationRow(
                icon = Icons.Default.Lock,
                title = stringResource(SettingsPage.PRIVACY.titleRes),
                summary = privacySummary,
                onClick = { onOpen(SettingsPage.PRIVACY) },
                modifier = Modifier.testTag("settings_privacy_row")
            )
        }
        HintText(
            text = stringResource(
                R.string.settings_version,
                BuildConfig.VERSION_NAME
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppsPage(
    ruleSettings: RuleSettingsUiState,
    viewModel: SettingsViewModel
) {
    var showAppListDisclosure by remember { mutableStateOf(false) }
    var showAppPicker by remember { mutableStateOf(false) }

    SettingsPageColumn {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.apps_selected_count,
                        ruleSettings.monitoredCount
                    ),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FilledTonalButton(
                    onClick = { showAppListDisclosure = true },
                    modifier = Modifier.testTag("choose_apps_button")
                ) {
                    Text(stringResource(R.string.choose_apps))
                }
            }
        }
        if (ruleSettings.apps.isEmpty()) {
            HintText(
                text = stringResource(R.string.no_apps_configured),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 32.dp)
            )
        }
        ruleSettings.apps.forEach { appRule ->
            AppRuleCard(
                state = appRule,
                onMonitoredChange = { viewModel.setMonitored(appRule.packageName, it) },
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
                    },
                    modifier = Modifier.testTag("app_list_disclosure_confirm")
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
        AppPickerBottomSheet(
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
    val haptic = LocalHapticFeedback.current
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
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Switch(
                checked = state.monitored,
                onCheckedChange = { checked ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onMonitoredChange(checked)
                }
            )
        }
        ExpandableSection(visible = state.monitored) {
            OutlinedTextField(
                value = rule,
                onValueChange = { rule = it },
                label = { Text(stringResource(R.string.rule_label)) },
                placeholder = { Text(stringResource(R.string.rule_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2
            )
            ExpandableSection(visible = rule != state.semanticRule) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    FilledTonalButton(
                        onClick = { onSaveRule(rule) },
                        modifier = Modifier.align(Alignment.CenterEnd)
                    ) {
                        Text(stringResource(R.string.save_rule))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppPickerBottomSheet(
    state: RuleSettingsUiState,
    onDismiss: () -> Unit,
    onMonitoredChange: (String, Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.choose_apps),
                        style = MaterialTheme.typography.headlineSmall
                    )
                    HintText(stringResource(R.string.apps_selected_count, state.monitoredCount))
                }
                FilledTonalButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("app_picker_done_button")
                ) {
                    Text(stringResource(R.string.done))
                }
            }
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(stringResource(R.string.search_apps)) },
                leadingIcon = {
                    Icon(imageVector = Icons.Default.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.corpus_clear_search)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("app_picker_search_input")
            )
            if (state.isAppListLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                }
            } else if (filteredApps.isEmpty()) {
                HintText(
                    text = stringResource(
                        if (searchQuery.isBlank()) {
                            R.string.no_apps_available
                        } else {
                            R.string.no_apps_match_search
                        }
                    ),
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(
                        items = filteredApps,
                        key = AppRuleUiState::packageName
                    ) { appRule ->
                        AppPickerRow(
                            state = appRule,
                            onMonitoredChange = { checked ->
                                onMonitoredChange(appRule.packageName, checked)
                            },
                            modifier = Modifier.animateItem(
                                fadeInSpec = NotiClawMotion.effectsFast(),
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

@Composable
private fun AppPickerRow(
    state: AppRuleUiState,
    onMonitoredChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onMonitoredChange(!state.monitored)
            }
            .padding(horizontal = 8.dp, vertical = 8.dp),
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
        Checkbox(checked = state.monitored, onCheckedChange = null)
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
    val resources = LocalResources.current
    val app = context.applicationContext as NotiClawApp
    val scope = rememberCoroutineScope()
    var importMessage by remember { mutableStateOf<String?>(null) }
    val modelBackendStatus by viewModel.modelBackendStatus.collectAsStateWithLifecycle()
    val modelBackendPreference by viewModel.modelBackendPreference.collectAsStateWithLifecycle()
    val modelTestState by viewModel.modelTestState.collectAsStateWithLifecycle()
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                importMessage = resources.getString(R.string.importing_model)
                val result = withContext(Dispatchers.IO) {
                    runCatching { app.modelManager.importModel(uri) }
                }
                result.onSuccess {
                    onModelImported(it)
                    viewModel.resetModelTest()
                    importMessage = resources.getString(R.string.model_imported_success)
                    Timber.i(
                        "event=model_imported displayName=%s file=%s sizeBytes=%d sha256=%s",
                        it.displayName ?: "unknown",
                        it.file.name,
                        it.sizeBytes,
                        it.sha256
                    )
                }.onFailure {
                    importMessage = it.message ?: resources.getString(R.string.model_import_failed)
                    Timber.e(it, "event=model_import_failed")
                }
            }
        }
    }
    val testRunning = modelTestState is ModelTestState.Running

    SettingsPageColumn {
        SectionCard(title = stringResource(R.string.local_model_title)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = activeModel?.let { model ->
                        model.displayName ?: stringResource(R.string.local_model_title)
                    } ?: stringResource(R.string.settings_model_none),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                HintText(
                    activeModel?.let { ModelDisplayNameParser.formatSize(it.sizeBytes) }
                        ?: stringResource(R.string.no_model_imported)
                )
                activeModel?.originalFileName
                    ?.takeIf { it.isNotBlank() && it != activeModel.displayName }
                    ?.let { originalName ->
                        HintText(
                            text = originalName,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        modelPicker.launch(
                            arrayOf("application/octet-stream", "application/zip", "*/*")
                        )
                    },
                    enabled = !testRunning,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("import_model_button")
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
                    modifier = Modifier
                        .weight(1f)
                        .testTag("test_model_button")
                ) {
                    Text(stringResource(R.string.test_local_model))
                }
            }
            ExpandableSection(visible = importMessage != null) {
                importMessage?.let { HintText(it, color = MaterialTheme.colorScheme.primary) }
            }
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
    AnimatedContent(
        targetState = state,
        transitionSpec = {
            fadeIn(NotiClawMotion.effectsDefault()) togetherWith
                fadeOut(NotiClawMotion.effectsFast())
        },
        label = "model_test_result"
    ) { current ->
        when (current) {
            ModelTestState.Idle -> Unit
            ModelTestState.Running -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                HintText(stringResource(R.string.model_test_wait_message))
            }
            is ModelTestState.Success -> {
                val result = current.result
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    HintText(
                        text = stringResource(
                            R.string.model_test_ok,
                            formatDuration(result.warmRun.durationMillis)
                        ),
                        color = MaterialTheme.colorScheme.primary
                    )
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
            is ModelTestState.Failure -> HintText(
                text = stringResource(R.string.model_test_failed, current.reason),
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun RemoteModelSection(viewModel: SettingsViewModel) {
    val resources = LocalResources.current
    val remoteAiConfig by viewModel.remoteAiConfig.collectAsStateWithLifecycle()
    val remoteTestState by viewModel.remoteTestState.collectAsStateWithLifecycle()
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
        ExpandableSection(visible = remoteAiConfig.enabled) {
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
                        remoteSavedMessage = resources.getString(R.string.remote_ai_saved)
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
                ),
                highlighted = !remoteActive
            )
            StatusRow(
                label = stringResource(R.string.forward_section_title),
                value = stringResource(
                    if (forwardingEnabled) R.string.status_enabled else R.string.status_disabled
                ),
                highlighted = !forwardingEnabled
            )
            StatusRow(
                label = stringResource(R.string.status_telemetry),
                value = stringResource(
                    if (privacyStatus.telemetryEnabled) R.string.status_enabled else R.string.status_none
                ),
                highlighted = !privacyStatus.telemetryEnabled
            )
            StatusRow(
                label = stringResource(R.string.status_network_permission),
                value = stringResource(
                    if (privacyStatus.networkPermissionGranted) {
                        R.string.status_granted
                    } else {
                        R.string.status_not_granted
                    }
                ),
                highlighted = false
            )
        }
        HintText(
            text = stringResource(R.string.privacy_disclaimer),
            modifier = Modifier.padding(horizontal = 6.dp)
        )
    }
}

@Composable
private fun StatusRow(
    label: String,
    value: String,
    highlighted: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge
        )
        Tag(
            text = value,
            containerColor = if (highlighted) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            },
            contentColor = if (highlighted) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

private fun formatDuration(durationMillis: Long): String =
    "%.1f s".format(durationMillis / 1_000.0)
