package dev.ian.noticlaw

import android.app.Application
import dev.ian.noticlaw.ai.local.AndroidLiteRtEngine
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtNotificationAnalyzer
import dev.ian.noticlaw.ai.local.ModelManager
import dev.ian.noticlaw.ai.remote.HttpChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfigStore
import dev.ian.noticlaw.ai.remote.RemoteChatAnalyzer
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.corpus.CorpusConfigStore
import dev.ian.noticlaw.corpus.CorpusRepository
import dev.ian.noticlaw.corpus.MessageSampleRepository
import dev.ian.noticlaw.corpus.VocalLabCorpusExporter
import dev.ian.noticlaw.corpus.VocalLabCorpusSynthesizer
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.diagnostics.DiagnosticFileTree
import dev.ian.noticlaw.domain.action.ActionEngine
import dev.ian.noticlaw.domain.action.NotificationCanceller
import dev.ian.noticlaw.domain.analyzer.DecisionMerger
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
import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.forward.ForwardRetryQueue
import dev.ian.noticlaw.forward.ForwardRuleMatcher
import dev.ian.noticlaw.forward.ForwardSender
import dev.ian.noticlaw.forward.OkHttpForwardSender
import dev.ian.noticlaw.forward.RoomForwardQueueStore
import dev.ian.noticlaw.forward.WorkManagerForwardScheduler
import dev.ian.noticlaw.plugin.CorpusCollectorSinkPlugin
import dev.ian.noticlaw.plugin.ForwardSinkPlugin
import dev.ian.noticlaw.plugin.PluginConfigStore
import dev.ian.noticlaw.plugin.PluginRegistry
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.service.KeepAliveService
import dev.ian.noticlaw.service.NotificationProcessor
import dev.ian.noticlaw.service.ReliabilityConfigStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import timber.log.Timber

class NotiClawApp : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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

    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        Timber.plant(DiagnosticFileTree(this))
        Thread.getDefaultUncaughtExceptionHandler()?.let { existingHandler ->
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                Timber.e(
                    throwable,
                    "event=uncaught_exception thread=%s",
                    thread.name
                )
                existingHandler.uncaughtException(thread, throwable)
            }
        }

        database = NotiClawDatabase.getInstance(this)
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
            scheduler = forwardScheduler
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

        pluginConfigStore = PluginConfigStore(this)
        forwardSinkPlugin = ForwardSinkPlugin(
            forwardCoordinator = forwardCoordinator,
            database = database
        )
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
                    onInferenceTimeout = onInferenceTimeout
                ),
                forwardSinkPlugin,
                CorpusCollectorSinkPlugin(
                    corpusRepository = corpusRepository,
                    messageSampleRepository = messageSampleRepository
                )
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

    fun createNotificationProcessor(canceller: NotificationCanceller): NotificationProcessor =
        NotificationProcessor(
            database = database,
            ruleProvider = ruleProvider,
            pluginOrchestrator = pluginOrchestrator,
            actionExecutor = ActionEngine(context = this, canceller = canceller),
            forwardCoordinator = forwardCoordinator,
            forwardSinkPlugin = forwardSinkPlugin,
            chargeAlertNotifier = chargeAlertNotifier,
            isForwardSinkEnabled = {
                pluginRegistry.isPluginEnabled(
                    ForwardSinkPlugin.PLUGIN_ID,
                    pluginConfigStore.config.value
                )
            }
        )

    /**
     * Idempotent: restarts the optional keep-alive service and re-schedules queued
     * forwards. Listener re-binding is left to the listener and the keep-alive watchdog,
     * which can tell a lost binding from one that has not connected yet.
     */
    fun restoreBackgroundWork() {
        runCatching {
            KeepAliveService.sync(this, reliabilityConfigStore.config.value.keepAliveEnabled)
            if (forwardConfigStore.config.value.egressAllowed) {
                forwardScheduler.ensureRecoveryScheduled()
                forwardScheduler.recoverNow()
            }
        }.onFailure { Timber.w(it, "event=restore_background_work_failed") }
    }

    override fun onTrimMemory(level: Int) {
        Timber.w("event=memory_trim level=%d", level)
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
        applicationScope.launch { localModelEngine.release() }
        super.onLowMemory()
    }
}
