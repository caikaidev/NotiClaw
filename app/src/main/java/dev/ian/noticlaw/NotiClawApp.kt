package dev.ian.noticlaw

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.os.Build
import android.provider.Telephony
import androidx.core.content.edit
import dev.ian.noticlaw.ai.local.AndroidLiteRtEngine
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtNotificationAnalyzer
import dev.ian.noticlaw.ai.local.ModelManager
import dev.ian.noticlaw.ai.remote.CloudflareRelayConfigStore
import dev.ian.noticlaw.ai.remote.HttpChatCompletionTransport
import dev.ian.noticlaw.ai.remote.HttpCloudflareRelayTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfigStore
import dev.ian.noticlaw.ai.remote.RemoteChatAnalyzer
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.corpus.CorpusConfigStore
import dev.ian.noticlaw.corpus.CorpusRepository
import dev.ian.noticlaw.corpus.EveningReviewExporter
import dev.ian.noticlaw.corpus.MessageSampleRepository
import dev.ian.noticlaw.corpus.VocalLabCorpusExporter
import dev.ian.noticlaw.corpus.VocalLabCorpusSynthesizer
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.diagnostics.DiagnosticFileTree
import dev.ian.noticlaw.domain.action.ActionEngine
import dev.ian.noticlaw.domain.action.NotificationCanceller
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionMerger
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.analyzer.DeferredModelAnalyzer
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarSourcePolicy
import dev.ian.noticlaw.domain.message.ChargeSmsDetector
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.analyzer.NotificationDecisionPipeline
import dev.ian.noticlaw.domain.plugin.AiModelDecisionPlugin
import dev.ian.noticlaw.domain.plugin.FastRuleDecisionPlugin
import dev.ian.noticlaw.domain.plugin.PluginOrchestrator
import dev.ian.noticlaw.domain.plugin.TextNormalizerEnricherPlugin
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleProvider
import dev.ian.noticlaw.domain.rules.RuleRepository
import dev.ian.noticlaw.forward.AndroidDeviceStateSource
import dev.ian.noticlaw.forward.ChargeAlertNotifier
import dev.ian.noticlaw.forward.DeviceActivityTracker
import dev.ian.noticlaw.forward.DeviceStateChecker
import dev.ian.noticlaw.forward.ForwardAuditRecorder
import dev.ian.noticlaw.forward.ForwardConfigStore
import dev.ian.noticlaw.forward.ForwardCoordinator
import dev.ian.noticlaw.forward.ForwardDeduplicator
import dev.ian.noticlaw.forward.ForwardMessage
import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.forward.ForwardRetryQueue
import dev.ian.noticlaw.forward.ForwardRuleMatcher
import dev.ian.noticlaw.forward.ForwardSender
import dev.ian.noticlaw.forward.OkHttpForwardSender
import dev.ian.noticlaw.forward.RoomForwardQueueStore
import dev.ian.noticlaw.forward.SmsSources
import dev.ian.noticlaw.forward.WorkManagerForwardScheduler
import dev.ian.noticlaw.ear.AndroidAudioEnvironmentSource
import dev.ian.noticlaw.ear.AndroidTtsPlayer
import dev.ian.noticlaw.ear.AudioEnvironmentGuard
import dev.ian.noticlaw.ear.CompositeEarSpeechPlayer
import dev.ian.noticlaw.ear.EarBriefingCoordinator
import dev.ian.noticlaw.ear.EarConfigStore
import dev.ian.noticlaw.ear.EarCorpusCache
import dev.ian.noticlaw.ear.EarLearningBudgetStore
import dev.ian.noticlaw.ear.EarPipelineTrace
import dev.ian.noticlaw.ear.EarPlaybackService
import dev.ian.noticlaw.ear.EarSpokenCorpusRecorder
import dev.ian.noticlaw.ear.EarStage
import dev.ian.noticlaw.ear.EarStageOutcome
import dev.ian.noticlaw.ear.EarSpeechPlayer
import dev.ian.noticlaw.ear.EarTranslator
import dev.ian.noticlaw.ear.EveningReviewSyncGateway
import dev.ian.noticlaw.ear.HeadphoneStateMonitor
import dev.ian.noticlaw.ear.LocalTranslationBudgetPolicy
import dev.ian.noticlaw.ear.NoOpEveningReviewSyncGateway
import dev.ian.noticlaw.ear.SherpaOnnxTtsEngine
import dev.ian.noticlaw.ear.TtsModelManager
import dev.ian.noticlaw.plugin.CorpusCollectorSinkPlugin
import dev.ian.noticlaw.plugin.EarBriefingSinkPlugin
import dev.ian.noticlaw.plugin.ForwardSinkPlugin
import dev.ian.noticlaw.plugin.PluginConfigStore
import dev.ian.noticlaw.plugin.PluginRegistry
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.service.KeepAliveService
import dev.ian.noticlaw.service.ListenerHealth
import dev.ian.noticlaw.service.ListenerHealthPolicy
import dev.ian.noticlaw.service.NotificationDeduplicator
import dev.ian.noticlaw.service.NotificationProcessor
import dev.ian.noticlaw.service.RawHistorySeed
import dev.ian.noticlaw.service.ReliabilityConfigStore
import dev.ian.noticlaw.service.ServiceRecoveryCoordinator
import dev.ian.noticlaw.service.SharedPrefsNotificationDeduplicatorStore
import dev.ian.noticlaw.ui.utils.PermissionUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

class NotiClawApp : Application() {
    private val appCoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Timber.e(throwable, "event=unhandled_coroutine_exception")
    }
    val applicationScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + appCoroutineExceptionHandler
    )
    private var startupListenerCheckJob: Job? = null

    lateinit var database: NotiClawDatabase
        private set

    lateinit var decisionPipeline: NotificationDecisionPipeline
        private set

    lateinit var ruleProvider: RuleProvider
        private set
    lateinit var ruleRepository: RuleRepository
        private set
    lateinit var modelManager: ModelManager
        private set
    lateinit var localModelEngine: AndroidLiteRtEngine
        private set
    lateinit var remoteAiConfigStore: RemoteAiConfigStore
        private set
    lateinit var remoteTransport: HttpChatCompletionTransport
        private set
    lateinit var routingAnalyzer: RoutingAnalyzer
        private set
    lateinit var forwardConfigStore: ForwardConfigStore
        private set
    lateinit var forwardSender: ForwardSender
        private set
    lateinit var forwardAuditRecorder: ForwardAuditRecorder
        private set
    lateinit var forwardCoordinator: ForwardCoordinator
        private set
    lateinit var deviceActivityTracker: DeviceActivityTracker
        private set
    lateinit var deviceStateChecker: DeviceStateChecker
        private set
    lateinit var corpusConfigStore: CorpusConfigStore
        private set
    lateinit var corpusRepository: CorpusRepository
        private set
    lateinit var corpusExporter: VocalLabCorpusExporter
        private set
    lateinit var corpusSynthesizer: VocalLabCorpusSynthesizer
        private set
    lateinit var pluginConfigStore: PluginConfigStore
        private set
    lateinit var pluginRegistry: PluginRegistry
        private set
    lateinit var pluginOrchestrator: PluginOrchestrator
        private set
    lateinit var forwardSinkPlugin: ForwardSinkPlugin
        private set
    lateinit var forwardQueue: ForwardRetryQueue
        private set
    lateinit var forwardQueueCounts: Flow<ForwardQueueCounts>
        private set
    lateinit var forwardScheduler: WorkManagerForwardScheduler
        private set
    lateinit var chargeAlertNotifier: ChargeAlertNotifier
        private set
    lateinit var messageSampleRepository: MessageSampleRepository
        private set
    lateinit var reliabilityConfigStore: ReliabilityConfigStore
        private set
    lateinit var deferredModelAnalyzer: DeferredModelAnalyzer
        private set
    lateinit var earConfigStore: EarConfigStore
        private set
    lateinit var earLearningBudgetStore: EarLearningBudgetStore
        private set
    lateinit var cloudflareRelayConfigStore: CloudflareRelayConfigStore
        private set
    lateinit var cloudflareRelayTransport: HttpCloudflareRelayTransport
        private set
    lateinit var eveningReviewExporter: EveningReviewExporter
        private set
    var eveningReviewSyncGateway: EveningReviewSyncGateway = NoOpEveningReviewSyncGateway
        private set
    lateinit var headphoneStateMonitor: HeadphoneStateMonitor
        private set
    lateinit var ttsModelManager: TtsModelManager
        private set
    lateinit var sherpaTtsEngine: SherpaOnnxTtsEngine
        private set
    lateinit var earTtsPlayer: EarSpeechPlayer
        private set
    lateinit var earTranslator: EarTranslator
        private set
    lateinit var earBriefingCoordinator: EarBriefingCoordinator
        private set
    lateinit var earBriefingSinkPlugin: EarBriefingSinkPlugin
        private set
    lateinit var notificationDeduplicator: NotificationDeduplicator
        private set
    private var dedupSeedJob: Job? = null
    private val warmUpRunning = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        Timber.plant(DiagnosticFileTree(this))
        val existingHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            Timber.e(
                throwable,
                "event=uncaught_exception thread=%s",
                thread.name
            )
            ServiceRecoveryCoordinator.schedulePostCrashRecovery(this)
            existingHandler?.uncaughtException(thread, throwable)
        }
        logPreviousProcessExitIfNew()

        ListenerHealth.init(this)
        database = NotiClawDatabase.getInstance(this)
        notificationDeduplicator = NotificationDeduplicator(
            store = SharedPrefsNotificationDeduplicatorStore(this)
        )
        dedupSeedJob = applicationScope.launch(Dispatchers.IO) {
            runCatching {
                val recent = database.rawNotificationDao().getRecentForDedup()
                notificationDeduplicator.seedFromRawHistory(
                    recent.map { row ->
                        RawHistorySeed(
                            notificationKey = row.notificationKey,
                            packageName = row.packageName,
                            isSmsSource = isSmsSource(row.packageName),
                            content = row.content,
                            observationStatus = row.observationStatus,
                            postedAt = row.timestamp,
                            capturedAt = row.capturedAt
                        )
                    }
                )
            }.onFailure {
                Timber.w(it, "event=dedup_history_seed_failed")
            }
        }
        modelManager = ModelManager(this)
        localModelEngine = AndroidLiteRtEngine(this, modelManager)
        ruleRepository = RuleRepository(this)
        ruleProvider = ruleRepository
        remoteAiConfigStore = RemoteAiConfigStore(this)
        remoteTransport = HttpChatCompletionTransport()
        routingAnalyzer = RoutingAnalyzer(
            remoteConfig = remoteAiConfigStore.config,
            remoteAnalyzer = RemoteChatAnalyzer(remoteAiConfigStore.config, remoteTransport),
            localAnalyzer = LiteRtNotificationAnalyzer(localModelEngine)
        )
        val inferenceScheduler = InferenceScheduler(
            queueTimeoutMillis = InferenceScheduler.QUEUE_TIMEOUT_MILLIS,
            inferenceTimeoutMillis = InferenceScheduler.BUSINESS_TIMEOUT_MILLIS
        )
        val fastRuleEngine = FastRuleEngine()
        val decisionMerger = DecisionMerger()
        val onInferenceTimeout: () -> Unit = {
            // Only the local engine needs a reset after a stuck native call;
            // a remote timeout has no engine state to recover.
            if (!routingAnalyzer.isRemoteActive) {
                localModelEngine.markInferenceTimedOut()
            }
        }
        decisionPipeline = NotificationDecisionPipeline(
            ruleEngine = fastRuleEngine,
            analyzer = routingAnalyzer,
            scheduler = inferenceScheduler,
            merger = decisionMerger,
            onInferenceTimeout = onInferenceTimeout
        )
        forwardConfigStore = ForwardConfigStore(this)
        forwardSender = OkHttpForwardSender()
        forwardAuditRecorder = ForwardAuditRecorder(database)
        deviceActivityTracker = DeviceActivityTracker().also { it.start(this) }
        deviceStateChecker = DeviceStateChecker(
            AndroidDeviceStateSource(this, deviceActivityTracker)
        )
        val forwardQueueStore = RoomForwardQueueStore(database.forwardQueueDao())
        forwardQueue = ForwardRetryQueue(forwardQueueStore)
        forwardQueueCounts = forwardQueueStore.observeCounts()
        forwardScheduler = WorkManagerForwardScheduler(this, forwardQueue)
        forwardCoordinator = ForwardCoordinator(
            configProvider = { forwardConfigStore.config.value },
            matcher = ForwardRuleMatcher(deviceStateChecker),
            deduplicator = ForwardDeduplicator(),
            scheduler = forwardScheduler,
            isSmsSource = ::isSmsSource
        )
        chargeAlertNotifier = ChargeAlertNotifier(this, { forwardConfigStore.config.value.charge })
        reliabilityConfigStore = ReliabilityConfigStore(this)
        corpusConfigStore = CorpusConfigStore(this)
        messageSampleRepository = MessageSampleRepository(
            context = this,
            database = database,
            configStore = corpusConfigStore,
            chargeRulesProvider = { forwardConfigStore.config.value.charge }
        )
        corpusRepository = CorpusRepository(database, corpusConfigStore)
        corpusExporter = VocalLabCorpusExporter(this, corpusRepository)
        corpusSynthesizer = VocalLabCorpusSynthesizer(
            localEngine = localModelEngine,
            remoteConfig = remoteAiConfigStore.config,
            remoteTransport = remoteTransport
        )

        deferredModelAnalyzer = DeferredModelAnalyzer(
            scope = applicationScope,
            analyzer = routingAnalyzer,
            scheduler = inferenceScheduler,
            merger = decisionMerger,
            warmUp = { routingAnalyzer.isRemoteActive || localModelEngine.warmUp() },
            onInferenceTimeout = onInferenceTimeout
        )

        pluginConfigStore = PluginConfigStore(this)
        forwardSinkPlugin = ForwardSinkPlugin(
            forwardCoordinator = forwardCoordinator,
            database = database
        )
        earConfigStore = EarConfigStore(this)
        earLearningBudgetStore = EarLearningBudgetStore(this)
        cloudflareRelayConfigStore = CloudflareRelayConfigStore(this)
        cloudflareRelayTransport = HttpCloudflareRelayTransport()
        eveningReviewExporter = EveningReviewExporter(this, corpusRepository)
        headphoneStateMonitor = HeadphoneStateMonitor(this)
        val audioEnvironmentGuard = AudioEnvironmentGuard(AndroidAudioEnvironmentSource(this))
        ttsModelManager = TtsModelManager(this, downloadScope = applicationScope)
        sherpaTtsEngine = SherpaOnnxTtsEngine(scope = applicationScope)
        val systemTtsPlayer = AndroidTtsPlayer(this) {
            earConfigStore.config.value.playbackMode == EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH
        }
        earTtsPlayer = CompositeEarSpeechPlayer(
            context = this,
            scope = applicationScope,
            configStore = earConfigStore,
            modelManager = ttsModelManager,
            sherpaEngine = sherpaTtsEngine,
            systemTtsPlayer = systemTtsPlayer
        )
        earTranslator = EarTranslator(
            localEngine = localModelEngine,
            inferenceScheduler = inferenceScheduler,
            remoteConfig = remoteAiConfigStore.config,
            remoteTransport = remoteTransport,
            corpusCache = object : EarCorpusCache {
                override suspend fun findEnglishByFingerprint(fingerprint: String): String? =
                    corpusRepository.findCachedEnglishByFingerprint(fingerprint)

                override suspend fun recordBriefingTranslation(
                    chineseText: String,
                    englishText: String,
                    sourcePackage: String,
                    sourceAppName: String?,
                    timestamp: Long
                ) {
                    corpusRepository.recordEarBriefingTranslation(
                        chineseText = chineseText,
                        englishText = englishText,
                        sourcePackage = sourcePackage,
                        sourceAppName = sourceAppName,
                        timestamp = timestamp
                    )
                }

                override suspend fun recordLearningSentence(
                    sourceText: String,
                    englishText: String,
                    keyPhrases: List<String>,
                    sourcePackage: String,
                    sourceAppName: String?,
                    learningSource: String,
                    timestamp: Long
                ) {
                    corpusRepository.recordEarLearningSentence(
                        sourceText = sourceText,
                        englishSentence = englishText,
                        keyPhrases = keyPhrases,
                        sourcePackage = sourcePackage,
                        sourceAppName = sourceAppName,
                        learningSource = learningSource,
                        timestamp = timestamp
                    )
                }
            },
            onLocalModelCold = { warmUpLocalModel(reason = "ear_briefing") },
            egressPolicyProvider = {
                DataEgressPolicy(
                    remoteNetworkAllowed = routingAnalyzer.isRemoteActive,
                    forwardAllowed = forwardConfigStore.config.value.egressAllowed
                )
            },
            cloudflareConfig = cloudflareRelayConfigStore.config,
            cloudflareTransport = cloudflareRelayTransport,
            localInferenceTimeoutProvider = {
                LocalTranslationBudgetPolicy.resolveBudgetMillis(
                    modelSizeBytes = modelManager.activeModel()?.sizeBytes,
                    backendName = localModelEngine.activeBackendName
                )
            }
        )
        earBriefingCoordinator = EarBriefingCoordinator(
            context = this,
            scope = applicationScope,
            configStore = earConfigStore,
            headphoneMonitor = headphoneStateMonitor,
            audioGuard = audioEnvironmentGuard,
            deviceStateChecker = deviceStateChecker,
            translator = earTranslator,
            ttsPlayer = earTtsPlayer,
            chargeRulesProvider = { forwardConfigStore.config.value.charge },
            onPluginEnabledSync = { enabled ->
                pluginConfigStore.setPluginEnabled(EarBriefingSinkPlugin.PLUGIN_ID, enabled)
            },
            budgetTracker = earLearningBudgetStore,
            spokenCorpusRecorder = EarSpokenCorpusRecorder { sourceText, englishSentence, keyPhrases, sourcePackage, sourceAppName, learningSource, spokenAtMillis ->
                corpusRepository.recordEarLearningSentence(
                    sourceText = sourceText,
                    englishSentence = englishSentence,
                    keyPhrases = keyPhrases,
                    sourcePackage = sourcePackage,
                    sourceAppName = sourceAppName,
                    learningSource = learningSource,
                    timestamp = spokenAtMillis
                )
            }
        )
        earBriefingCoordinator.startMonitoring()
        if (earConfigStore.config.value.enabled) {
            pluginConfigStore.setPluginEnabled(EarBriefingSinkPlugin.PLUGIN_ID, true)
        }
        earBriefingSinkPlugin = EarBriefingSinkPlugin(earBriefingCoordinator)
        pluginRegistry = PluginRegistry(
            initialPlugins = listOf(
                TextNormalizerEnricherPlugin(),
                FastRuleDecisionPlugin(
                    ruleEngine = fastRuleEngine,
                    merger = decisionMerger
                ),
                AiModelDecisionPlugin(
                    analyzer = routingAnalyzer,
                    scheduler = inferenceScheduler,
                    merger = decisionMerger,
                    onInferenceTimeout = onInferenceTimeout,
                    isModelLoaded = {
                        routingAnalyzer.isRemoteActive ||
                            !localModelEngine.isReady ||
                            localModelEngine.isLoaded
                    },
                    onModelCold = { warmUpLocalModel(reason = "notification") },
                    modelWaitBypass = ::chargeBypassReason
                ),
                forwardSinkPlugin,
                CorpusCollectorSinkPlugin(
                    corpusRepository = corpusRepository,
                    messageSampleRepository = messageSampleRepository
                ),
                earBriefingSinkPlugin
            )
        )
        pluginOrchestrator = PluginOrchestrator(
            enrichersProvider = pluginRegistry::enrichers,
            decisionPluginsProvider = pluginRegistry::decisionPlugins,
            sinkPluginsProvider = pluginRegistry::sinkPlugins,
            runtimeConfigProvider = { pluginConfigStore.config.value },
            egressPolicyProvider = {
                DataEgressPolicy(
                    remoteNetworkAllowed = routingAnalyzer.isRemoteActive,
                    forwardAllowed = forwardConfigStore.config.value.egressAllowed
                )
            }
        )

        restoreBackgroundWork()

        Timber.i(
            "event=app_started version=%s(%d) debug=%s sdk=%d plugins=%d",
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            BuildConfig.DEBUG,
            android.os.Build.VERSION.SDK_INT,
            pluginRegistry.allPlugins().size
        )
    }

    suspend fun awaitDeduplicatorReady() {
        dedupSeedJob?.join()
    }

    fun createNotificationProcessor(canceller: NotificationCanceller): NotificationProcessor =
        NotificationProcessor(
            database = database,
            ruleProvider = ruleProvider,
            pluginOrchestrator = pluginOrchestrator,
            actionExecutor = ActionEngine(context = this, canceller = canceller),
            forwardCoordinator = forwardCoordinator,
            forwardSinkPlugin = forwardSinkPlugin,
            chargeAlertNotifier = chargeAlertNotifier,
            deferredModelAnalyzer = deferredModelAnalyzer,
            isForwardSinkEnabled = {
                pluginRegistry.isPluginEnabled(
                    ForwardSinkPlugin.PLUGIN_ID,
                    pluginConfigStore.config.value
                )
            },
            onDeferredDecision = { notification, decision ->
                if (
                    earConfigStore.config.value.enabled &&
                    earConfigStore.config.value.onlyHighPriority &&
                    pluginRegistry.isPluginEnabled(
                        EarBriefingSinkPlugin.PLUGIN_ID,
                        pluginConfigStore.config.value
                    )
                ) {
                    earBriefingCoordinator.submit(notification, decision)
                }
            },
            deduplicator = notificationDeduplicator,
            isSmsSource = ::isSmsSource,
            awaitDeduplicatorReady = ::awaitDeduplicatorReady,
            onDeduplicated = { notification, reason ->
                traceEarArrival(
                    packageName = notification.packageName,
                    key = notification.key,
                    outcome = EarStageOutcome.SKIP,
                    reason = "duplicate_${reason.code}"
                )
            }
        )

    /**
     * Loads the local model in the background so the first notification does not pay
     * the cold start. No-op when the remote model is active, no model is installed,
     * the model is already loaded, or a warm-up is running.
     */
    fun warmUpLocalModel(reason: String) {
        if (routingAnalyzer.isRemoteActive) return
        if (!warmUpRunning.compareAndSet(false, true)) return
        applicationScope.launch {
            try {
                if (!localModelEngine.isReady || localModelEngine.isLoaded) return@launch
                Timber.i("event=model_warm_up_started reason=%s", reason)
                localModelEngine.warmUp()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=model_warm_up_error reason=%s", reason)
            } finally {
                warmUpRunning.set(false)
            }
        }
    }

    /** Ear briefing is on and its sink plugin is enabled. */
    val isEarBriefingActive: Boolean
        get() = earConfigStore.config.value.enabled &&
            pluginRegistry.isPluginEnabled(EarBriefingSinkPlugin.PLUGIN_ID, pluginConfigStore.config.value)

    /** True when a notification from an app outside the monitored list should still reach ear briefing. */
    fun shouldBriefUnmonitored(packageName: String): Boolean =
        isEarBriefingActive && EarSourcePolicy.shouldBriefUnmonitored(
            scope = earConfigStore.config.value.briefScope,
            packageName = packageName,
            isSmsSource = isSmsSource(packageName)
        )

    /**
     * Sends an unmonitored-app notification straight to ear briefing. It is only read aloud:
     * no rules, model, dismissal, forwarding, or storage run for it.
     */
    fun submitEarOnly(notification: NormalizedNotification) {
        EarPipelineTrace.record(
            stage = EarStage.ARRIVAL,
            outcome = EarStageOutcome.PASS,
            key = notification.key,
            reason = "ear_only_unmonitored",
            detail = "package=${notification.packageName} observation=${notification.observation.status}"
        )
        earBriefingCoordinator.submit(notification, EAR_ONLY_DECISION)
    }

    /** Records why a notification never reached ear briefing; silent while ear briefing is off. */
    fun traceEarArrival(packageName: String, key: String, outcome: EarStageOutcome, reason: String) {
        if (!isEarBriefingActive) return
        EarPipelineTrace.record(
            stage = EarStage.ARRIVAL,
            outcome = outcome,
            key = key,
            reason = reason,
            detail = "package=$packageName"
        )
    }
    /** True for the SMS broadcast and for the notifications of any system or default messaging app. */
    fun isSmsSource(packageName: String): Boolean {
        val defaultSms = runCatching { Telephony.Sms.getDefaultSmsPackage(this) }.getOrNull()
        return SmsSources.isSmsSource(packageName, defaultSms)
    }

    /** An unmonitored notification is still processed when it is an SMS and SMS forwarding is on. */
    fun shouldProcessAsSmsSource(packageName: String): Boolean =
        forwardConfigStore.config.value.smsForwardAllowed && isSmsSource(packageName)

    /** Charge notices are forwarded on rules alone; the model verdict is not awaited. */
    private fun chargeBypassReason(notification: NormalizedNotification): String? {
        val charge = forwardConfigStore.config.value.charge
        if (!charge.enabled) return null
        val message = ForwardMessage.from(notification)
        return ChargeSmsDetector.detect(message.body, message.sender, charge)?.let { "charge notice" }
    }

    /**
     * Idempotent: restarts configured foreground services, ensures the periodic
     * recovery watchdog is scheduled, checks listener binding after the startup
     * grace period, and re-schedules queued forwards.
     */
    fun restoreBackgroundWork() {
        runCatching {
            KeepAliveService.sync(this, reliabilityConfigStore.config.value.keepAliveEnabled)
            EarPlaybackService.sync(this, earConfigStore.config.value.enabled)
            if (forwardConfigStore.config.value.egressAllowed) {
                forwardScheduler.ensureRecoveryScheduled()
                forwardScheduler.recoverNow()
            }
            ServiceRecoveryCoordinator.ensureWatchdogScheduled(this)
            scheduleStartupListenerHealthCheck()
        }.onFailure { Timber.w(it, "event=restore_background_work_failed") }
    }

    private fun scheduleStartupListenerHealthCheck() {
        if (startupListenerCheckJob?.isActive == true) return
        if (!PermissionUtils.isNotificationListenerEnabled(this)) return
        if (ListenerHealth.state.value.connected) return
        startupListenerCheckJob = applicationScope.launch {
            delay(ListenerHealthPolicy.STARTUP_GRACE_MILLIS + 1_000L)
            if (PermissionUtils.isNotificationListenerEnabled(this@NotiClawApp) &&
                !ListenerHealth.state.value.connected
            ) {
                Timber.w("event=startup_listener_not_connected action=request_rebind")
                ListenerHealth.requestRebind(this@NotiClawApp)
                delay(ListenerHealthPolicy.REBIND_GRACE_MILLIS + 1_000L)
                if (PermissionUtils.isNotificationListenerEnabled(this@NotiClawApp) &&
                    !ListenerHealth.state.value.connected
                ) {
                    Timber.w("event=startup_listener_still_disconnected action=force_rebind")
                    ListenerHealth.forceRebind(this@NotiClawApp)
                }
            }
        }
    }

    private fun logPreviousProcessExitIfNew() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val activityManager = getSystemService(ActivityManager::class.java) ?: return
            val latest = activityManager.getHistoricalProcessExitReasons(packageName, 0, 1)
                .firstOrNull() ?: return
            val prefs = getSharedPreferences(EXIT_PREFS_NAME, MODE_PRIVATE)
            val lastLoggedAt = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            if (latest.timestamp <= lastLoggedAt) return
            prefs.edit { putLong(KEY_LAST_EXIT_TS, latest.timestamp) }
            Timber.w(
                "event=previous_process_exit reason=%d reasonName=%s status=%d importance=%d pssKb=%d rssKb=%d ts=%d desc=%s",
                latest.reason,
                exitReasonName(latest.reason),
                latest.status,
                latest.importance,
                latest.pss,
                latest.rss,
                latest.timestamp,
                latest.description ?: "none"
            )
        }.onFailure { Timber.w(it, "event=previous_process_exit_check_failed") }
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "REASON_$reason"
    }

    private companion object {
        val EAR_ONLY_DECISION = NotificationDecision(
            priority = Priority.NORMAL,
            summary = null,
            confidence = 0f,
            reason = "Not in the monitored list; read aloud by ear briefing only.",
            source = DecisionSource.DEFAULT,
            action = ActionDirective.KEEP
        )
        const val EXIT_PREFS_NAME = "process_exit_tracker"
        const val KEY_LAST_EXIT_TS = "last_logged_exit_ts"
    }

    override fun onTrimMemory(level: Int) {
        Timber.w("event=memory_trim level=%d", level)
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_RUNNING_MODERATE && level != TRIM_MEMORY_UI_HIDDEN) {
            // Always release native TTS first (150-790 MB) to protect the 2.57 GB local LLM
            // from eviction and avoid 5-15s LLM cold reloads on the next notification.
            earTtsPlayer.releaseForMemoryPressure("trim_memory_$level")
        }
        @Suppress("DEPRECATION")
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL && level != TRIM_MEMORY_UI_HIDDEN) {
            // The loaded model holds on the order of gigabytes; give it back when the
            // system is under real pressure, but keep it across UI_HIDDEN so the next
            // notification does not pay a cold engine start.
            applicationScope.launch { localModelEngine.release() }
        }
        super.onTrimMemory(level)
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        Timber.e("event=low_memory")
        earTtsPlayer.releaseForMemoryPressure("low_memory")
        applicationScope.launch { localModelEngine.release() }
        super.onLowMemory()
    }
}
