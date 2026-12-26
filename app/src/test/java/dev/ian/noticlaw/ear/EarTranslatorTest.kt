package dev.ian.noticlaw.ear

import dev.ian.noticlaw.ai.local.HealthCheckGenerationResult
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import dev.ian.noticlaw.privacy.DataEgressPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTranslatorTest {

    private class FakeLiteRtEngine(
        override val isReady: Boolean = true,
        override val isLoaded: Boolean = true,
        private val reply: String = "Are you coming home for dinner tonight?"
    ) : LiteRtEngine {
        var freeformCalls = 0
        override suspend fun generate(prompt: String): String = reply
        override suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
            HealthCheckGenerationResult(output = reply)

        override suspend fun generateFreeform(prompt: String, maxOutputTokens: Int): String {
            freeformCalls++
            return reply
        }

        override suspend fun release() = Unit
    }

    private class FakeTransport(private val reply: String = "Your parcel arrived at the locker.") :
        ChatCompletionTransport {
        var calls = 0
        var lastPrompt: String? = null
        override suspend fun complete(request: ChatCompletionRequest): String {
            calls++
            lastPrompt = request.prompt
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
        chargeAlert: ChargeAlert? = null
    ) = EarBriefingCandidate(
        notificationKey = "k1",
        packageName = "com.tencent.mm",
        appName = "微信",
        conversationKey = "com.tencent.mm|mom",
        sender = "Mom",
        sanitizedText = text,
        briefChineseSummary = text,
        chargeAlert = chargeAlert,
        priority = Priority.NORMAL,
        postedAt = 1000L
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

        val result = translator.translate(candidate("今晚回家吃晚饭吗"), EarBriefingConfig(enabled = true))
        assertNull(result)
        assertEquals(1, warmUps)
        assertEquals(0, engine.freeformCalls)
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
}
