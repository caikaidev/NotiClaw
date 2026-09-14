package dev.ian.noticlaw

import android.app.Application
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.AndroidLiteRtEngine
import dev.ian.noticlaw.ai.local.LiteRtNotificationAnalyzer
import dev.ian.noticlaw.ai.local.ModelManager
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.domain.analyzer.DecisionMerger
import dev.ian.noticlaw.domain.analyzer.NotificationDecisionPipeline
import dev.ian.noticlaw.domain.rules.FastRuleEngine
import dev.ian.noticlaw.domain.rules.RuleProvider
import dev.ian.noticlaw.domain.rules.RuleRepository
import dev.ian.noticlaw.entitlement.EntitlementProvider
import dev.ian.noticlaw.entitlement.FreeEntitlementProvider
import timber.log.Timber

class NotiClawApp : Application() {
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
    lateinit var entitlementProvider: EntitlementProvider
        private set

    override fun onCreate() {
        super.onCreate()

        if (BuildConfig.DEBUG) {
            Timber.plant(Timber.DebugTree())
        }

        database = NotiClawDatabase.getInstance(this)
        modelManager = ModelManager(this)
        entitlementProvider = FreeEntitlementProvider()
        ruleRepository = RuleRepository(this)
        ruleProvider = ruleRepository
        decisionPipeline = NotificationDecisionPipeline(
            ruleEngine = FastRuleEngine(),
            analyzer = LiteRtNotificationAnalyzer(AndroidLiteRtEngine(this, modelManager)),
            scheduler = InferenceScheduler(timeoutMillis = 20_000),
            merger = DecisionMerger()
        )
        Timber.i("NotiClaw started with local-only notification pipeline")
    }
}
