package dev.ian.noticlaw.ear

import dev.ian.noticlaw.ai.local.HealthCheckGenerationResult
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.CloudflareRelayConfig
import dev.ian.noticlaw.ai.remote.CloudflareRelayRequest
import dev.ian.noticlaw.ai.remote.CloudflareRelayTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarTruncationDetector
import dev.ian.noticlaw.domain.ear.TruncationAnalysis
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import dev.ian.noticlaw.privacy.DataEgressPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTranslatorTest {

    private class FakeLiteRtEngine(
        override val isReady: Boolean = true,
        override val isLoaded: Boolean = true,
        private val reply: String = "Are you coming home for dinner tonight?",
        private val delayMillis: Long = 0L,
        private val throwError: Exception? = null
    ) : LiteRtEngine {
        var freeformCalls = 0
        var lastPrompt: String? = null

        override suspend fun generate(prompt: String): String = reply
        override suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
            HealthCheckGenerationResult(output = reply)

        override suspend fun generateFreeform(prompt: String, maxOutputTokens: Int): String {
            freeformCalls++
            lastPrompt = prompt
            if (delayMillis > 0L) delay(delayMillis)
            throwError?.let { throw it }
            return reply
        }

        override suspend fun release() = Unit
    }

    private class FakeTransport(
        private val reply: String = "Your parcel arrived at the locker.",
        private val delayMillis: Long = 0L,
        private val throwError: Exception? = null
    ) : ChatCompletionTransport {
        var calls = 0
        var lastPrompt: String? = null
        override suspend fun complete(request: ChatCompletionRequest): String {
            calls++
            lastPrompt = request.prompt
            if (delayMillis > 0L) delay(delayMillis)
            throwError?.let { throw it }
            return reply
        }
    }

    private class InMemoryCorpusCache(initial: Map<String, String> = emptyMap()) : EarCorpusCache {
        val entries = LinkedHashMap<String, String>(initial)
        var writeBacks = 0

        override suspend fun findEnglishByFingerprint(fingerprint: String): String? =
            entries[fingerprint]

        override suspend fun recordBriefingTranslation(
            chineseText: String,
            englishText: String,
            sourcePackage: String,
            sourceAppName: String?,
            timestamp: Long
        ) {
            writeBacks++
            entries[ChineseCorpusProcessor.buildFingerprint(chineseText)] = englishText
        }
    }

    private fun candidate(
        text: String,
        chargeAlert: ChargeAlert? = null,
        sender: String? = "Mom",
        title: String? = null,
        context: String? = null,
        truncation: TruncationAnalysis = TruncationAnalysis(isTruncated = false)
    ) = EarBriefingCandidate(
        notificationKey = "k1",
        packageName = "com.tencent.mm",
        appName = "微信",
        conversationKey = "com.tencent.mm|mom",
        sender = sender,
        sanitizedText = text,
        briefChineseSummary = text,
        chargeAlert = chargeAlert,
        priority = Priority.NORMAL,
        postedAt = 1000L,
        sanitizedTitle = title,
        sanitizedContext = context,
        truncation = truncation
    )

    @Test
    fun chargeAlertsUseDeterministicTemplateWithoutCallingLlm() = runTest {
        val engine = FakeLiteRtEngine()
        val transport = FakeTransport()
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = transport,
            corpusCache = InMemoryCorpusCache()
        )
        val alert = ChargeAlert(ChargeKind.DEDUCTION, "6.00", "美团单车", "扣款")
        val result = translator.translate(
            candidate("扣款6.00元", chargeAlert = alert),
            EarBriefingConfig(enabled = true, maskChargeAmounts = false)
        )
        assertEquals(TranslationSource.L0_CHARGE_TEMPLATE, result?.source)
        assertEquals("Charge alert: 6 yuan at Meituan Bike.", result?.englishText)
        assertEquals(0, engine.freeformCalls)
        assertEquals(0, transport.calls)
    }

    @Test
    fun usesSharedCorpusCacheThenMemoryCacheWithoutCallingLlm() = runTest {
        val engine = FakeLiteRtEngine()
        val zh = "明天上午十点开会"
        val cache = InMemoryCorpusCache(
            mapOf(ChineseCorpusProcessor.buildFingerprint(zh) to "We have a meeting at ten tomorrow morning.")
        )
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = cache
        )

        val first = translator.translate(candidate(zh), EarBriefingConfig(enabled = true))
        assertEquals(TranslationSource.L0_CORPUS_CACHE, first?.source)
        assertEquals("We have a meeting at ten tomorrow morning.", first?.englishText)

        val second = translator.translate(candidate(zh), EarBriefingConfig(enabled = true))
        assertEquals(TranslationSource.L0_MEMORY_CACHE, second?.source)
        assertEquals(0, engine.freeformCalls)
    }

    @Test
    fun rejectsChineseContaminatedCorpusCacheEntryAndFallsThroughToLocalModel() = runTest {
        val zh = "明天上午十点开会"
        val pollutedCache = InMemoryCorpusCache(
            mapOf(ChineseCorpusProcessor.buildFingerprint(zh) to "Meeting at 10am（明天上午开会）")
        )
        val engine = FakeLiteRtEngine(reply = "We have a meeting tomorrow at ten.")
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = pollutedCache
        )

        val result = translator.translate(candidate(zh), EarBriefingConfig(enabled = true))
        assertNotNull(result)
        assertEquals(TranslationSource.L1_LOCAL_MODEL, result?.source)
        assertEquals("We have a meeting tomorrow at ten.", result?.englishText)
        assertFalse(EarLanguageGuard.containsCjk(result!!.englishText))
        assertEquals(1, engine.freeformCalls)
    }

    @Test
    fun rejectsMixedChineseOutputFromLocalModelAndNeverCachesIt() = runTest {
        val engine = FakeLiteRtEngine(reply = "WeChat 消息：今晚回家吃饭吗")
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = cache
        )

        val outcome = translator.translateWithOutcome(
            candidate("今晚回家吃饭吗"),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(
            EarTranslationOutcome.Unavailable(TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH),
            outcome
        )
        assertEquals(0, cache.writeBacks)
    }

    @Test
    fun hotLocalModelTranslatesAndWritesBackToCorpusCache() = runTest {
        val engine = FakeLiteRtEngine(isReady = true, isLoaded = true)
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = cache
        )

        val zh = "今晚回家吃晚饭吗"
        val result = translator.translate(candidate(zh), EarBriefingConfig(enabled = true))
        assertEquals(TranslationSource.L1_LOCAL_MODEL, result?.source)
        assertEquals("Are you coming home for dinner tonight?", result?.englishText)
        assertEquals(1, engine.freeformCalls)
        assertEquals(1, cache.writeBacks)
        assertEquals(
            "Are you coming home for dinner tonight?",
            cache.entries[ChineseCorpusProcessor.buildFingerprint(zh)]
        )
    }

    @Test
    fun coldLocalModelSkipsAndTriggersWarmUp() = runTest {
        val engine = FakeLiteRtEngine(isReady = true, isLoaded = false)
        var warmUps = 0
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            onLocalModelCold = { warmUps++ }
        )

        val outcome = translator.translateWithOutcome(
            candidate("今晚回家吃晚饭吗"),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(
            EarTranslationOutcome.Unavailable(TranslationUnavailableReason.LOCAL_MODEL_COLD),
            outcome
        )
        assertEquals(1, warmUps)
        assertEquals(0, engine.freeformCalls)
    }

    @Test
    fun localInferenceTimeoutReturnsUnavailableWithoutThrowingCancellation() = runTest {
        val engine = FakeLiteRtEngine(isReady = true, isLoaded = true, delayMillis = 5_000L)
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            localInferenceTimeoutMillis = 200L
        )

        val outcome = translator.translateWithOutcome(
            candidate("明天下午去机场接人"),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(
            EarTranslationOutcome.Unavailable(TranslationUnavailableReason.LOCAL_INFERENCE_TIMEOUT),
            outcome
        )
    }

    @Test
    fun remoteFallbackRequiresExplicitOptInAndNeverIncludesSenderName() = runTest {
        val remoteConfig = MutableStateFlow(
            RemoteAiConfig(
                enabled = true,
                baseUrl = "https://llm.example.com",
                apiKey = "test-key",
                model = "test-model"
            )
        )
        val transport = FakeTransport()
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = FakeLiteRtEngine(isReady = false, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = remoteConfig,
            remoteTransport = transport,
            corpusCache = cache,
            egressPolicyProvider = { DataEgressPolicy(remoteNetworkAllowed = true) }
        )

        val skippedWhenOff = translator.translate(
            candidate("你的快递已到达菜鸟驿站"),
            EarBriefingConfig(enabled = true, allowRemoteTranslation = false)
        )
        assertNull(skippedWhenOff)
        assertEquals(0, transport.calls)

        val allowedWhenOptIn = translator.translate(
            candidate("你的快递已到达菜鸟驿站"),
            EarBriefingConfig(enabled = true, allowRemoteTranslation = true)
        )
        assertEquals(TranslationSource.L2_REMOTE_MODEL, allowedWhenOptIn?.source)
        assertEquals(1, transport.calls)
        assertEquals(1, cache.writeBacks)
        assertTrue(transport.lastPrompt?.contains("Mom") == false)
    }

    @Test
    fun truncatedNotificationUsesWarmLocalAiWithContextAndDoesNotPolluteCorpus() = runTest {
        val engine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            reply = "Incomplete message from Alex on WeChat about moving Friday's release review."
        )
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = cache
        )

        val rawBody = "关于周五发版评审会的时间调整，我们打算改成..."
        val truncatedCandidate = candidate(
            text = rawBody,
            sender = "Alex",
            title = "Release Plan",
            context = "Work group",
            truncation = EarTruncationDetector.detectText(rawBody)
        )

        val result = translator.translate(truncatedCandidate, EarBriefingConfig(enabled = true))
        assertNotNull(result)
        assertEquals(TranslationSource.L1_LOCAL_TRUNCATED_COMPLETION, result?.source)
        assertEquals(
            "Incomplete message from Alex on WeChat about moving Friday's release review.",
            result?.englishText
        )
        assertTrue(result!!.hasBuiltInLeadIn)
        assertFalse(EarLanguageGuard.containsCjk(result.englishText))
        assertEquals(1, engine.freeformCalls)
        assertTrue(engine.lastPrompt!!.contains("Release Plan"))
        assertTrue(engine.lastPrompt!!.contains("Work group"))
        assertTrue(engine.lastPrompt!!.contains("Alex on WeChat"))
        assertEquals("Truncated fragments must not pollute corpus DB", 0, cache.writeBacks)
    }

    @Test
    fun truncatedEnglishNotificationStillUsesLocalAiInsteadOfRawPassthrough() = runTest {
        val engine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            reply = "Incomplete message from Alex on WeChat about a flight delay."
        )
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache()
        )

        val rawBody = "Flight CA1831 to Shanghai has been delayed because of..."
        val truncatedCandidate = candidate(
            text = rawBody,
            sender = "Alex",
            truncation = EarTruncationDetector.detectText(rawBody)
        )

        val result = translator.translate(truncatedCandidate, EarBriefingConfig(enabled = true))
        assertEquals(TranslationSource.L1_LOCAL_TRUNCATED_COMPLETION, result?.source)
        assertEquals("Incomplete message from Alex on WeChat about a flight delay.", result?.englishText)
        assertEquals(1, engine.freeformCalls)
    }

    @Test
    fun truncatedNotificationDegradesImmediatelyWhenLocalModelIsCold() = runTest {
        val engine = FakeLiteRtEngine(isReady = true, isLoaded = false)
        var warmUps = 0
        val translator = EarTranslator(
            localEngine = engine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            onLocalModelCold = { warmUps++ }
        )

        val rawBody = "您的快递已到达小区西门快递柜，请于今日..."
        val truncatedCandidate = candidate(
            text = rawBody,
            sender = "顺丰速运",
            truncation = EarTruncationDetector.detectText(rawBody)
        )

        val result = translator.translate(truncatedCandidate, EarBriefingConfig(enabled = true))
        assertNotNull(result)
        assertEquals(TranslationSource.L0_TRUNCATED_FALLBACK, result?.source)
        assertEquals("Incomplete message from WeChat about a parcel locker.", result?.englishText)
        assertTrue(result!!.hasBuiltInLeadIn)
        assertFalse(EarLanguageGuard.containsCjk(result.englishText))
        assertEquals(1, warmUps)
        assertEquals(0, engine.freeformCalls)
    }

    @Test
    fun truncatedNotificationDegradesWithinLatencyBudgetOnTimeoutOrBusyQueue() = runTest {
        val slowEngine = FakeLiteRtEngine(isReady = true, isLoaded = true, delayMillis = 5_000L)
        val translator = EarTranslator(
            localEngine = slowEngine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            localQueueTimeoutMillis = 150L,
            localInferenceTimeoutMillis = 200L
        )

        val rawBody = "Please check the staging server deployment logs before..."
        val truncatedCandidate = candidate(
            text = rawBody,
            sender = "Alex",
            truncation = EarTruncationDetector.detectText(rawBody)
        )

        val timedOutResult = translator.translate(truncatedCandidate, EarBriefingConfig(enabled = true))
        assertNotNull(timedOutResult)
        assertEquals(TranslationSource.L0_TRUNCATED_FALLBACK, timedOutResult?.source)
        assertTrue(timedOutResult!!.englishText.startsWith("Incomplete message from Alex on WeChat about "))
        assertFalse(EarLanguageGuard.containsCjk(timedOutResult.englishText))

        // Queue-busy timeout also degrades cleanly.
        val busyScheduler = InferenceScheduler(queueTimeoutMillis = 100L, inferenceTimeoutMillis = 5_000L)
        val blocker = launch {
            busyScheduler.run { delay(2_000L) }
        }
        delay(20L)
        val busyTranslator = EarTranslator(
            localEngine = FakeLiteRtEngine(isReady = true, isLoaded = true),
            inferenceScheduler = busyScheduler,
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            localQueueTimeoutMillis = 100L,
            localInferenceTimeoutMillis = 200L
        )
        val busyResult = busyTranslator.translate(truncatedCandidate, EarBriefingConfig(enabled = true))
        assertEquals(TranslationSource.L0_TRUNCATED_FALLBACK, busyResult?.source)
        assertFalse(EarLanguageGuard.containsCjk(busyResult!!.englishText))
        blocker.cancel()
    }

    @Test
    fun truncatedNotificationDegradesWhenLocalAiReturnsChineseOrEllipsisEcho() = runTest {
        val cjkEchoEngine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            reply = "WeChat 消息：快递到了..."
        )
        val translator = EarTranslator(
            localEngine = cjkEchoEngine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache()
        )

        val rawBody = "您的外卖骑手已取餐正在..."
        val result = translator.translate(
            candidate(
                text = rawBody,
                sender = "外卖骑手",
                truncation = EarTruncationDetector.detectText(rawBody)
            ),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(TranslationSource.L0_TRUNCATED_FALLBACK, result?.source)
        assertEquals("Incomplete message from WeChat about a food delivery.", result?.englishText)
        assertFalse(EarLanguageGuard.containsCjk(result!!.englishText))
    }

    @Test
    fun rejectsChineseOutputFromRemoteModelAndNeverFallsBackToChinese() = runTest {
        val remoteConfig = MutableStateFlow(
            RemoteAiConfig(
                enabled = true,
                baseUrl = "https://llm.example.com",
                apiKey = "test-key",
                model = "test-model"
            )
        )
        val transport = FakeTransport(reply = "Translation: 你的快递已到达")
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = FakeLiteRtEngine(isReady = false, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = remoteConfig,
            remoteTransport = transport,
            corpusCache = cache,
            egressPolicyProvider = { DataEgressPolicy(remoteNetworkAllowed = true) }
        )

        val outcome = translator.translateWithOutcome(
            candidate("你的快递已到达菜鸟驿站"),
            EarBriefingConfig(enabled = true, allowRemoteTranslation = true)
        )
        assertEquals(
            EarTranslationOutcome.Unavailable(TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH),
            outcome
        )
        assertEquals(0, cache.writeBacks)
    }

    @Test
    fun pollutedCorpusCacheWithColdLocalModelNeverLeaksChinese() = runTest {
        val zh = "明天下午三点开会"
        val pollutedCache = InMemoryCorpusCache(
            mapOf(ChineseCorpusProcessor.buildFingerprint(zh) to "3pm 明天开会")
        )
        var warmUps = 0
        val translator = EarTranslator(
            localEngine = FakeLiteRtEngine(isReady = true, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = pollutedCache,
            onLocalModelCold = { warmUps++ }
        )

        val outcome = translator.translateWithOutcome(
            candidate(zh),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(
            EarTranslationOutcome.Unavailable(TranslationUnavailableReason.LOCAL_MODEL_COLD),
            outcome
        )
        assertEquals(1, warmUps)
    }

    private class FakeCloudflareTransport(
        private val reply: String = "SENTENCE: Your package is ready to pick up.\nPHRASES: ready to | pick up",
        private val delayMillis: Long = 0L,
        private val throwError: Exception? = null
    ) : CloudflareRelayTransport {
        var calls = 0
        var lastPrompt: String? = null
        override suspend fun generate(request: CloudflareRelayRequest): String {
            calls++
            lastPrompt = request.prompt
            if (delayMillis > 0L) delay(delayMillis)
            throwError?.let { throw it }
            return reply
        }
    }

    @Test
    fun cloudflareRelayRewritesRedactedNonSensitiveNotificationAndNeverSendsSensitiveOnes() = runTest {
        val cfConfig = MutableStateFlow(
            CloudflareRelayConfig(
                enabled = true,
                endpoint = CloudflareRelayConfig.DEFAULT_ENDPOINT,
                model = CloudflareRelayConfig.DEFAULT_MODEL,
                relayToken = "test-relay-token"
            )
        )
        val cfTransport = FakeCloudflareTransport()
        val localEngine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            reply = "SENTENCE: Are you coming home for dinner tonight?\nPHRASES: coming home | for dinner"
        )
        val cache = InMemoryCorpusCache()
        val translator = EarTranslator(
            localEngine = localEngine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = cache,
            cloudflareConfig = cfConfig,
            cloudflareTransport = cfTransport
        )

        // 1. Non-sensitive delivery notification uses CF relay with PII redacted locally.
        val deliveryCandidate = EarBriefingCandidate(
            notificationKey = "k_cf_deliv",
            packageName = "com.cainiao.wireless",
            appName = "菜鸟",
            conversationKey = "cainiao|1",
            sender = "李明",
            sanitizedText = "收件人：李明，快递已送到北京市朝阳区建国路88号驿站，请今晚来拿",
            briefChineseSummary = "快递已送到驿站",
            chargeAlert = null,
            priority = Priority.NORMAL,
            postedAt = 1_000L
        )
        val cloudResult = translator.translate(deliveryCandidate, EarBriefingConfig(enabled = true))
        assertNotNull(cloudResult)
        assertEquals(TranslationSource.L2_CLOUDFLARE_RELAY, cloudResult!!.source)
        assertEquals("Your package is ready to pick up.", cloudResult.englishText)
        assertEquals(listOf("ready to", "pick up"), cloudResult.keyPhrases)
        assertEquals(1, cfTransport.calls)
        assertFalse("Sender name must not leak to cloud", cfTransport.lastPrompt!!.contains("李明"))
        assertFalse("Address must not leak to cloud", cfTransport.lastPrompt!!.contains("建国路88号"))

        // 2. Private WeChat message MUST NOT be sent to CF relay by default; falls back to local model.
        val privateChat = candidate("今晚回家吃晚饭吗", sender = "Mom")
        val localResult = translator.translate(privateChat, EarBriefingConfig(enabled = true))
        assertNotNull(localResult)
        assertEquals(TranslationSource.L1_LOCAL_MODEL, localResult!!.source)
        assertEquals("Are you coming home for dinner tonight?", localResult.englishText)
        assertEquals("CF relay must not be called for private chats by default", 1, cfTransport.calls)
        assertEquals(1, localEngine.freeformCalls)
    }

    @Test
    fun cloudflareRelayFailureAndCircuitBreakerNeverBlockLocalFallback() = runTest {
        var now = 10_000L
        val cfConfig = MutableStateFlow(
            CloudflareRelayConfig(
                enabled = true,
                relayToken = "test-relay-token"
            )
        )
        val failingCf = FakeCloudflareTransport(throwError = java.io.IOException("network down"))
        val localEngine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            reply = "SENTENCE: Your package arrived at the locker.\nPHRASES: arrived at | the locker"
        )
        val translator = EarTranslator(
            localEngine = localEngine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            cloudflareConfig = cfConfig,
            cloudflareTransport = failingCf,
            clock = { now }
        )

        val base = EarBriefingCandidate(
            notificationKey = "k_fail",
            packageName = "com.cainiao.wireless",
            appName = "菜鸟",
            conversationKey = "cainiao|fail",
            sender = null,
            sanitizedText = "您的快递已到达菜鸟驿站",
            briefChineseSummary = null,
            chargeAlert = null,
            priority = Priority.NORMAL,
            postedAt = 1_000L
        )

        // Three failures open the circuit breaker; every call still succeeds via local model.
        repeat(3) { i ->
            val res = translator.translate(
                base.copy(notificationKey = "k_$i", sanitizedText = "您的快递已到达第${i}号柜"),
                EarBriefingConfig(enabled = true)
            )
            assertEquals(TranslationSource.L1_LOCAL_MODEL, res?.source)
        }
        assertEquals(3, failingCf.calls)

        // Fourth call during cooldown skips CF immediately (calls stays 3) and uses local model.
        val fourth = translator.translate(
            base.copy(notificationKey = "k_4", sanitizedText = "您的快递已到达第4号柜"),
            EarBriefingConfig(enabled = true)
        )
        assertEquals(TranslationSource.L1_LOCAL_MODEL, fourth?.source)
        assertEquals("Circuit breaker must skip CF during cooldown", 3, failingCf.calls)
    }

    @Test
    fun defaultLocalTranslationBudgetHandlesWarmQwen317bLatencyAndAdaptsByModel() = runTest {
        assertTrue(
            "Default local translation budget must cover 4.1s warm GPU latency",
            EarTranslator.DEFAULT_LOCAL_INFERENCE_TIMEOUT_MILLIS >= 6_000L
        )
        val mib = 1024L * 1024L
        assertEquals(5_000L, LocalTranslationBudgetPolicy.resolveBudgetMillis(500L * mib, "GPU"))
        assertEquals(7_000L, LocalTranslationBudgetPolicy.resolveBudgetMillis(500L * mib, "CPU"))
        assertEquals(6_500L, LocalTranslationBudgetPolicy.resolveBudgetMillis(1_400L * mib, "GPU"))
        assertEquals(8_500L, LocalTranslationBudgetPolicy.resolveBudgetMillis(1_400L * mib, "CPU"))
        assertEquals(8_000L, LocalTranslationBudgetPolicy.resolveBudgetMillis(2_600L * mib, "GPU"))
        assertEquals(10_000L, LocalTranslationBudgetPolicy.resolveBudgetMillis(2_600L * mib, "CPU"))
        assertEquals(6_000L, LocalTranslationBudgetPolicy.resolveBudgetMillis(null, "GPU"))

        // Verify a 4.1s warm GPU inference succeeds under default/adaptive budget.
        val warmQwenEngine = FakeLiteRtEngine(
            isReady = true,
            isLoaded = true,
            delayMillis = 4_100L,
            reply = "SENTENCE: Your meeting starts at ten.\nPHRASES: starts at"
        )
        val translator = EarTranslator(
            localEngine = warmQwenEngine,
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = FakeTransport(),
            corpusCache = InMemoryCorpusCache(),
            localInferenceTimeoutProvider = {
                LocalTranslationBudgetPolicy.resolveBudgetMillis(1_400L * mib, "GPU")
            }
        )
        val result = translator.translate(candidate("明天上午十点开会"), EarBriefingConfig(enabled = true))
        assertNotNull(result)
        assertEquals(TranslationSource.L1_LOCAL_MODEL, result?.source)
        assertEquals("Your meeting starts at ten.", result?.englishText)
    }
}
