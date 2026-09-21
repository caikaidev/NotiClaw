package dev.ian.noticlaw

import android.app.Application
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.AndroidLiteRtEngine
import dev.ian.noticlaw.ai.local.LiteRtNotificationAnalyzer
import dev.ian.noticlaw.ai.local.ModelManager
import dev.ian.noticlaw.ai.remote.HttpChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfigStore
import dev.ian.noticlaw.ai.remote.RemoteChatAnalyzer
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.diagnostics.DiagnosticFileTree
import dev.ian.noticlaw.domain.analyzer.DecisionMerger
import dev.ian.noticlaw.domain.analyzer.NotificationDecisionPipeline
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleProvider
import dev.ian.noticlaw.domain.rules.RuleRepository
import dev.ian.noticlaw.entitlement.EntitlementProvider
import dev.ian.noticlaw.entitlement.FreeEntitlementProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

class NotiClawApp : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    lateinit var entitlementProvider: EntitlementProvider
        private set

    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }
        if (BuildConfig.DISTRIBUTION == "dev") {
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
        }

        database = NotiClawDatabase.getInstance(this)
        modelManager = ModelManager(this)
        localModelEngine = AndroidLiteRtEngine(this, modelManager)
        entitlementProvider = FreeEntitlementProvider()
        ruleRepository = RuleRepository(this)
        ruleProvider = ruleRepository
        remoteAiConfigStore = RemoteAiConfigStore(this)
        remoteTransport = HttpChatCompletionTransport()
        routingAnalyzer = RoutingAnalyzer(
            remoteConfig = remoteAiConfigStore.config,
            remoteAnalyzer = RemoteChatAnalyzer(remoteAiConfigStore.config, remoteTransport),
            localAnalyzer = LiteRtNotificationAnalyzer(localModelEngine)
        )
        decisionPipeline = NotificationDecisionPipeline(
            ruleEngine = FastRuleEngine(),
            analyzer = routingAnalyzer,
            scheduler = InferenceScheduler(
                queueTimeoutMillis = InferenceScheduler.QUEUE_TIMEOUT_MILLIS,
                inferenceTimeoutMillis = InferenceScheduler.BUSINESS_TIMEOUT_MILLIS
            ),
            merger = DecisionMerger(),
            onInferenceTimeout = {
                // Only the local engine needs a reset after a stuck native call;
                // a remote timeout has no engine state to recover.
                if (!routingAnalyzer.isRemoteActive) {
                    localModelEngine.markInferenceTimedOut()
                }
            }
        )
        Timber.i(
            "event=app_started version=%s(%d) distribution=%s debug=%s sdk=%d",
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
            BuildConfig.DISTRIBUTION,
            BuildConfig.DEBUG,
            android.os.Build.VERSION.SDK_INT
        )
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
