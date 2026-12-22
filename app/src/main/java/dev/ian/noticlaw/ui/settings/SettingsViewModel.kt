package dev.ian.noticlaw.ui.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.ai.local.ModelBackendPreference
import dev.ian.noticlaw.ai.local.ModelBackendStatus
import dev.ian.noticlaw.ai.local.ModelHealthCheckResult
import dev.ian.noticlaw.ai.local.ModelHealthChecker
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.CloudflareRelayConfig
import dev.ian.noticlaw.ai.remote.CloudflareRelayRequest
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.corpus.EveningReviewExportFormat
import dev.ian.noticlaw.corpus.EveningReviewExportSummary
import dev.ian.noticlaw.data.local.PackageStat
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLearningBudgetState
import dev.ian.noticlaw.domain.ear.EarLearningRewriteParser
import dev.ian.noticlaw.domain.ear.EarPromptBuilder
import dev.ian.noticlaw.domain.ear.EveningReviewFormatter
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.TtsModelTier
import dev.ian.noticlaw.domain.rules.RuleConfiguration
import dev.ian.noticlaw.ear.TtsEngineStatus
import dev.ian.noticlaw.ear.TtsPackInstallState
import dev.ian.noticlaw.ear.TtsTestResult
import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardMessage
import dev.ian.noticlaw.forward.ForwardSendResult
import dev.ian.noticlaw.forward.ForwardSource
import dev.ian.noticlaw.forward.ForwardTargetType
import dev.ian.noticlaw.plugin.EarBriefingSinkPlugin
import dev.ian.noticlaw.plugin.PluginDescriptor
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale

data class AppRuleUiState(
    val packageName: String,
    val appName: String,
    val capturedCount: Int,
    val monitored: Boolean,
    val semanticRule: String
)

data class RuleSettingsUiState(
    val apps: List<AppRuleUiState> = emptyList(),
    val availableApps: List<AppRuleUiState> = emptyList(),
    val monitoredCount: Int = 0,
    val isAppListLoading: Boolean = false
)

private data class AppCatalogState(
    val apps: List<LaunchableApp> = emptyList(),
    val loading: Boolean = false
)

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val repository = app.ruleRepository
    private val launcherAppRepository = LauncherAppRepository(
        packageManager = application.packageManager,
        ownPackageName = application.packageName
    )
    private val appCatalog = MutableStateFlow(AppCatalogState())
    private val modelHealthChecker = ModelHealthChecker(app.localModelEngine)
    private val _modelTestState = MutableStateFlow<ModelTestState>(ModelTestState.Idle)
    private val _remoteTestState = MutableStateFlow<RemoteTestState>(RemoteTestState.Idle)

    val modelBackendStatus: StateFlow<ModelBackendStatus> = app.localModelEngine.backendStatus
    val modelBackendPreference: StateFlow<ModelBackendPreference> =
        app.localModelEngine.backendPreference
    val modelTestState: StateFlow<ModelTestState> = _modelTestState.asStateFlow()
    val remoteAiConfig: StateFlow<RemoteAiConfig> = app.remoteAiConfigStore.config
    val remoteTestState: StateFlow<RemoteTestState> = _remoteTestState.asStateFlow()
    private val _forwardTestState = MutableStateFlow<ForwardTestState>(ForwardTestState.Idle)
    val forwardConfig: StateFlow<ForwardConfig> = app.forwardConfigStore.config
    val forwardTestState: StateFlow<ForwardTestState> = _forwardTestState.asStateFlow()
    private val _earTtsTestState = MutableStateFlow<EarTtsTestState>(EarTtsTestState.Idle)
    private val _cloudflareTestState = MutableStateFlow<CloudflareRelayTestState>(CloudflareRelayTestState.Idle)
    private val _eveningReviewExportState =
        MutableStateFlow<EveningReviewExportState>(EveningReviewExportState.Idle)
    val earBriefingConfig: StateFlow<EarBriefingConfig> = app.earConfigStore.config
    val earLearningBudget: StateFlow<EarLearningBudgetState> = app.earLearningBudgetStore.state
    val todayLearnedCount: StateFlow<Int> = app.corpusRepository
        .observeLearnedCountForDate(EveningReviewFormatter.localDateKey(System.currentTimeMillis()))
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0
        )
    val cloudflareRelayConfig: StateFlow<CloudflareRelayConfig> = app.cloudflareRelayConfigStore.config
    val cloudflareTestState: StateFlow<CloudflareRelayTestState> = _cloudflareTestState.asStateFlow()
    val eveningReviewExportState: StateFlow<EveningReviewExportState> = _eveningReviewExportState.asStateFlow()
    val headphoneState: StateFlow<HeadphoneConnectionState> = app.headphoneStateMonitor.state
    val earTtsStatus: StateFlow<TtsEngineStatus> = app.earTtsPlayer.status
    val earTtsPackStates: StateFlow<Map<TtsModelTier, TtsPackInstallState>> =
        app.ttsModelManager.packStates
    val earTtsTestState: StateFlow<EarTtsTestState> = _earTtsTestState.asStateFlow()
    val plugins: StateFlow<List<PluginDescriptor>> = app.pluginConfigStore.config
        .map { config -> app.pluginRegistry.descriptors(config) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = app.pluginRegistry.descriptors(app.pluginConfigStore.config.value)
        )
    val ruleSettings: StateFlow<RuleSettingsUiState> = combine(
        app.database.rawNotificationDao().getPackageStats(),
        repository.configuration,
        appCatalog
    ) { packages, configuration, catalog ->
        val availableApps = buildAppRuleStates(
            launchableApps = catalog.apps,
            capturedPackages = packages,
            configuration = configuration
        )
        RuleSettingsUiState(
            apps = availableApps.filter { it.monitored || it.capturedCount > 0 },
            availableApps = availableApps,
            monitoredCount = configuration.monitoredPackages.size,
            isAppListLoading = catalog.loading
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RuleSettingsUiState()
    )

    fun setMonitored(packageName: String, monitored: Boolean) {
        repository.setMonitored(
            packageName = packageName,
            monitored = monitored
        )
        Timber.i(
            "event=monitoring_changed package=%s monitored=%s",
            packageName,
            monitored
        )
    }

    fun saveRule(packageName: String, rule: String) {
        repository.saveSemanticRule(packageName, rule)
        Timber.i(
            "event=semantic_rule_changed package=%s ruleChars=%d",
            packageName,
            rule.trim().length
        )
    }

    fun setModelBackendPreference(preference: ModelBackendPreference) {
        viewModelScope.launch {
            app.localModelEngine.setBackendPreference(preference)
            resetModelTest()
        }
    }

    fun testLocalModel() {
        if (_modelTestState.value is ModelTestState.Running) {
            return
        }
        viewModelScope.launch {
            _modelTestState.value = ModelTestState.Running
            Timber.i("event=model_health_check_started")
            try {
                app.localModelEngine.resetBackendSelection()
                val result = withContext(Dispatchers.Default) {
                    modelHealthChecker.run()
                }
                Timber.i(
                    "event=model_health_check_completed backend=%s coldMs=%d warmMs=%d coldWithinBudget=%s warmWithinBudget=%s fallback=%s",
                    result.warmRun.backendName ?: "unknown",
                    result.coldRun.durationMillis,
                    result.warmRun.durationMillis,
                    result.coldRunWithinBudget,
                    result.warmRunWithinBudget,
                    result.coldRun.backendFallbackReason ?: "none"
                )
                _modelTestState.value = ModelTestState.Success(result)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.e(failure, "event=model_health_check_failed")
                _modelTestState.value = ModelTestState.Failure(
                    failure.message ?: failure.javaClass.simpleName
                )
            }
        }
    }

    fun resetModelTest() {
        if (_modelTestState.value !is ModelTestState.Running) {
            _modelTestState.value = ModelTestState.Idle
        }
    }

    fun saveRemoteAiConfig(config: RemoteAiConfig) {
        val previous = app.remoteAiConfigStore.config.value
        app.remoteAiConfigStore.save(config)
        if (previous.enabled != config.enabled) {
            Timber.i("event=remote_ai_toggled enabled=%s", config.enabled)
        }
    }

    fun testRemoteModel() {
        if (_remoteTestState.value is RemoteTestState.Running) {
            return
        }
        val config = app.remoteAiConfigStore.config.value
        if (!config.isUsable) {
            _remoteTestState.value = RemoteTestState.Failure("incomplete configuration")
            return
        }
        viewModelScope.launch {
            _remoteTestState.value = RemoteTestState.Running
            Timber.i("event=remote_model_test_started model=%s", config.model)
            val startedAt = System.nanoTime()
            try {
                val reply = app.remoteTransport.complete(
                    ChatCompletionRequest(
                        endpoint = config.chatCompletionsUrl,
                        apiKey = config.apiKey,
                        model = config.model,
                        prompt = REMOTE_TEST_PROMPT,
                        maxOutputTokens = REMOTE_TEST_MAX_TOKENS
                    )
                )
                val durationMillis = (System.nanoTime() - startedAt) / NANOS_PER_MILLISECOND
                Timber.i("event=remote_model_test_completed durationMs=%d", durationMillis)
                _remoteTestState.value = RemoteTestState.Success(
                    durationMillis = durationMillis,
                    replyPreview = reply.replace('\n', ' ').take(MAX_REPLY_PREVIEW_CHARS)
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=remote_model_test_failed")
                _remoteTestState.value = RemoteTestState.Failure(
                    failure.message ?: failure.javaClass.simpleName
                )
            }
        }
    }

    fun resetRemoteTest() {
        if (_remoteTestState.value !is RemoteTestState.Running) {
            _remoteTestState.value = RemoteTestState.Idle
        }
    }

    /** Returns false when the secrets could not be encrypted and nothing was saved. */
    fun saveForwardConfig(config: ForwardConfig): Boolean {
        val previous = app.forwardConfigStore.config.value
        val saved = app.forwardConfigStore.save(config)
        if (saved && previous.enabled != config.enabled) {
            Timber.i("event=forwarding_toggled enabled=%s", config.enabled)
        }
        if (saved && config.egressAllowed) {
            app.forwardScheduler.ensureRecoveryScheduled()
        }
        return saved
    }

    fun testForward(type: ForwardTargetType) {
        if (_forwardTestState.value is ForwardTestState.Running) {
            return
        }
        val target = app.forwardConfigStore.config.value.targetFor(type)
        if (target == null) {
            _forwardTestState.value = ForwardTestState.Failure(type, "not configured")
            return
        }
        // The probe carries no notification content, so this passes before opt-in.
        val allowed = DataEgressPolicy().isAllowed(
            DataEgressRequest(
                target = DataEgressTarget.FORWARD,
                containsNotificationContent = false,
                userInitiated = true
            )
        )
        if (!allowed) {
            return
        }
        viewModelScope.launch {
            _forwardTestState.value = ForwardTestState.Running(type)
            val message = ForwardMessage(
                title = "NotiClaw",
                body = "Test push from NotiClaw",
                sender = "NotiClaw",
                packageName = app.packageName,
                appName = "NotiClaw",
                timestamp = System.currentTimeMillis(),
                source = ForwardSource.TEST
            )
            val result = app.forwardSender.send(target.buildRequest(message))
            Timber.i("event=forward_test_completed target=%s success=%s", type, result is ForwardSendResult.Success)
            _forwardTestState.value = when (result) {
                ForwardSendResult.Success -> ForwardTestState.Success(type)
                is ForwardSendResult.Retryable -> ForwardTestState.Failure(type, result.reason)
                is ForwardSendResult.Permanent -> ForwardTestState.Failure(type, result.reason)
            }
        }
    }

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        if (pluginId == EarBriefingSinkPlugin.PLUGIN_ID) {
            app.earBriefingCoordinator.setEnabledFromUser(enabled)
        } else {
            app.pluginConfigStore.setPluginEnabled(pluginId, enabled)
        }
        Timber.i("event=plugin_toggled pluginId=%s enabled=%s", pluginId, enabled)
    }

    fun setEarBriefingEnabled(enabled: Boolean) {
        app.earBriefingCoordinator.setEnabledFromUser(enabled)
        Timber.i("event=ear_briefing_toggled enabled=%s", enabled)
    }

    fun updateEarBriefingConfig(transform: (EarBriefingConfig) -> EarBriefingConfig) {
        app.earConfigStore.update(transform)
    }

    fun resetEarTemplateFamiliarity() {
        app.earLearningBudgetStore.resetTemplateFamiliarity()
        Timber.i("event=ear_template_familiarity_reset")
    }

    fun saveCloudflareRelayConfig(config: CloudflareRelayConfig): Boolean {
        val saved = app.cloudflareRelayConfigStore.save(config)
        Timber.i(
            "event=ear_cf_relay_config_saved saved=%s enabled=%s",
            saved,
            config.enabled
        )
        return saved
    }

    fun testCloudflareRelay(candidateConfig: CloudflareRelayConfig) {
        if (_cloudflareTestState.value is CloudflareRelayTestState.Running) return
        if (!candidateConfig.hasValidEndpoint || candidateConfig.relayToken.isBlank()) {
            _cloudflareTestState.value = CloudflareRelayTestState.Failure("endpoint_or_token_missing")
            return
        }
        viewModelScope.launch {
            _cloudflareTestState.value = CloudflareRelayTestState.Running
            val startedAt = System.nanoTime()
            try {
                val prompt = EarPromptBuilder.buildLearningRewritePrompt(
                    sanitizedText = CLOUDFLARE_SYNTHETIC_TEST_TEXT,
                    sourceAppLabel = "Delivery"
                )
                val reply = app.cloudflareRelayTransport.generate(
                    CloudflareRelayRequest(
                        endpoint = candidateConfig.normalizedEndpoint,
                        relayToken = candidateConfig.relayToken,
                        model = candidateConfig.normalizedModel,
                        prompt = prompt,
                        maxTokens = 96
                    )
                )
                val durationMs = (System.nanoTime() - startedAt) / NANOS_PER_MILLISECOND
                val parsed = EarLearningRewriteParser.parse(reply)
                Timber.i(
                    "event=ear_cf_relay_test_done durationMs=%d parsed=%s",
                    durationMs,
                    parsed != null
                )
                if (parsed != null) {
                    _cloudflareTestState.value = CloudflareRelayTestState.Success(
                        durationMillis = durationMs,
                        preview = parsed.sentence
                    )
                } else {
                    _cloudflareTestState.value = CloudflareRelayTestState.Failure("invalid_english_output")
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=ear_cf_relay_test_failed")
                _cloudflareTestState.value = CloudflareRelayTestState.Failure(
                    failure.message ?: failure.javaClass.simpleName
                )
            }
        }
    }

    fun suggestedEveningReviewFileName(format: EveningReviewExportFormat): String =
        app.eveningReviewExporter.suggestedFileName(format = format)

    fun exportEveningReview(destination: Uri, format: EveningReviewExportFormat) {
        if (_eveningReviewExportState.value is EveningReviewExportState.Exporting) return
        viewModelScope.launch {
            _eveningReviewExportState.value = EveningReviewExportState.Exporting
            _eveningReviewExportState.value = runCatching {
                app.eveningReviewExporter.exportForDate(
                    destination = destination,
                    format = format
                )
            }.fold(
                onSuccess = EveningReviewExportState::Success,
                onFailure = { failure ->
                    Timber.w(failure, "event=ear_evening_review_export_failed")
                    EveningReviewExportState.Failure(failure.message ?: failure.javaClass.simpleName)
                }
            )
        }
    }

    fun addTrustedBluetoothDevice(name: String) {
        app.earConfigStore.addTrustedBluetoothDevice(name)
        Timber.i("event=ear_trusted_bt_added")
    }

    fun removeTrustedBluetoothDevice(name: String) {
        app.earConfigStore.removeTrustedBluetoothDevice(name)
        Timber.i("event=ear_trusted_bt_removed")
    }

    fun refreshEarBriefingStatus() {
        app.headphoneStateMonitor.refreshSnapshot()
        app.earTtsPlayer.refreshStatus()
    }

    fun testEarBriefingTts() {
        if (_earTtsTestState.value is EarTtsTestState.Speaking) return
        viewModelScope.launch {
            _earTtsTestState.value = EarTtsTestState.Speaking
            val rate = app.earConfigStore.config.value.speechRate
            val result = app.earTtsPlayer.speakTestSampleDetailed(rate)
            _earTtsTestState.value = if (result.success) {
                EarTtsTestState.Success(result)
            } else {
                EarTtsTestState.Failure(result.errorReason)
            }
        }
    }

    fun downloadTtsVoicePack(tier: TtsModelTier) {
        app.ttsModelManager.startDownload(tier)
    }

    fun pauseTtsVoicePackDownload(tier: TtsModelTier) {
        app.ttsModelManager.pauseDownload(tier)
    }

    fun cancelTtsVoicePackDownload(tier: TtsModelTier) {
        app.ttsModelManager.cancelDownload(tier)
    }

    fun importTtsVoicePack(tier: TtsModelTier, uri: Uri) {
        viewModelScope.launch {
            if (app.sherpaTtsEngine.currentLoadedTier == tier) {
                app.sherpaTtsEngine.release("reimport")
            }
            app.ttsModelManager.importVoicePack(tier, uri)
            app.earTtsPlayer.refreshStatus()
        }
    }

    fun deleteTtsVoicePack(tier: TtsModelTier) {
        viewModelScope.launch {
            if (app.sherpaTtsEngine.currentLoadedTier == tier) {
                app.sherpaTtsEngine.release("pack_deleted")
            }
            app.ttsModelManager.deleteVoicePack(tier)
            app.earTtsPlayer.refreshStatus()
        }
    }

    fun movePlugin(pluginId: String, moveUp: Boolean) {
        val updatedPriorities = app.pluginRegistry.computeStageReorder(
            pluginId = pluginId,
            moveUp = moveUp,
            config = app.pluginConfigStore.config.value
        ) ?: return
        app.pluginConfigStore.setPluginPriorities(updatedPriorities)
        Timber.i("event=plugin_reordered pluginId=%s moveUp=%s", pluginId, moveUp)
    }

    fun resetPluginDefaults() {
        app.pluginConfigStore.resetDefaults()
        app.earBriefingCoordinator.setEnabledFromUser(false)
        Timber.i("event=plugins_reset_defaults")
    }

    fun loadLaunchableApps() {
        if (appCatalog.value.loading) {
            return
        }
        appCatalog.value = appCatalog.value.copy(loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            val apps = runCatching { launcherAppRepository.loadApps() }
                .getOrDefault(emptyList())
            appCatalog.value = AppCatalogState(
                apps = apps,
                loading = false
            )
        }
    }
}

sealed interface ModelTestState {
    data object Idle : ModelTestState
    data object Running : ModelTestState
    data class Success(val result: ModelHealthCheckResult) : ModelTestState
    data class Failure(val reason: String) : ModelTestState
}

sealed interface RemoteTestState {
    data object Idle : RemoteTestState
    data object Running : RemoteTestState
    data class Success(
        val durationMillis: Long,
        val replyPreview: String
    ) : RemoteTestState
    data class Failure(val reason: String) : RemoteTestState
}

sealed interface ForwardTestState {
    data object Idle : ForwardTestState
    data class Running(val target: ForwardTargetType) : ForwardTestState
    data class Success(val target: ForwardTargetType) : ForwardTestState
    data class Failure(val target: ForwardTargetType, val reason: String) : ForwardTestState
}

sealed interface EarTtsTestState {
    data object Idle : EarTtsTestState
    data object Speaking : EarTtsTestState
    data class Success(val result: TtsTestResult) : EarTtsTestState
    data class Failure(val reason: String? = null) : EarTtsTestState
}

sealed interface CloudflareRelayTestState {
    data object Idle : CloudflareRelayTestState
    data object Running : CloudflareRelayTestState
    data class Success(val durationMillis: Long, val preview: String) : CloudflareRelayTestState
    data class Failure(val reason: String) : CloudflareRelayTestState
}

sealed interface EveningReviewExportState {
    data object Idle : EveningReviewExportState
    data object Exporting : EveningReviewExportState
    data class Success(val summary: EveningReviewExportSummary) : EveningReviewExportState
    data class Failure(val reason: String) : EveningReviewExportState
}

private const val NANOS_PER_MILLISECOND = 1_000_000L
private const val MAX_REPLY_PREVIEW_CHARS = 120
private const val REMOTE_TEST_MAX_TOKENS = 16
private const val REMOTE_TEST_PROMPT = "Reply with the single word: OK"
private const val CLOUDFLARE_SYNTHETIC_TEST_TEXT = "您的快递已到达菜鸟驿站，请在今天晚上八点前取件。"

internal fun buildAppRuleStates(
    launchableApps: List<LaunchableApp>,
    capturedPackages: List<PackageStat>,
    configuration: RuleConfiguration
): List<AppRuleUiState> {
    val launchableByPackage = launchableApps.associateBy(LaunchableApp::packageName)
    val capturedByPackage = capturedPackages.associateBy(PackageStat::packageName)
    val packageNames = buildSet {
        addAll(launchableByPackage.keys)
        addAll(capturedByPackage.keys)
        addAll(configuration.monitoredPackages)
    }

    return packageNames.map { packageName ->
        AppRuleUiState(
            packageName = packageName,
            appName = launchableByPackage[packageName]?.label ?: packageName,
            capturedCount = capturedByPackage[packageName]?.count ?: 0,
            monitored = packageName in configuration.monitoredPackages,
            semanticRule = configuration.semanticRules[packageName].orEmpty()
        )
    }.sortedWith(
        compareByDescending<AppRuleUiState> { it.monitored }
            .thenByDescending { it.capturedCount > 0 }
            .thenBy { it.appName.lowercase(Locale.ROOT) }
            .thenBy(AppRuleUiState::packageName)
    )
}
