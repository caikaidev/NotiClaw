package dev.ian.noticlaw.ear

import dev.ian.noticlaw.ai.local.HealthCheckGenerationResult
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarBriefingFilter
import dev.ian.noticlaw.domain.ear.EarFilterOutcome
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarQueuedItem
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarBriefingScriptPlannerTest {

    private class FakeEngine(
        override val isReady: Boolean = true,
        override val isLoaded: Boolean = true,
        private val onFreeform: suspend (String) -> String = { "Dinner is ready at seven." }
    ) : LiteRtEngine {
        override suspend fun generate(prompt: String): String = ""
        override suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
            HealthCheckGenerationResult(output = "")

        override suspend fun generateFreeform(prompt: String, maxOutputTokens: Int): String =
            onFreeform(prompt)

        override suspend fun release() = Unit
    }

    private object NoopTransport : ChatCompletionTransport {
        override suspend fun complete(request: ChatCompletionRequest): String =
            error("Remote transport should not be called")
    }

    private object EmptyCorpusCache : EarCorpusCache {
        override suspend fun findEnglishByFingerprint(fingerprint: String): String? = null
        override suspend fun recordBriefingTranslation(
            chineseText: String,
            englishText: String,
            sourcePackage: String,
            sourceAppName: String?,
            timestamp: Long
        ) = Unit
    }

    private fun decision(priority: Priority) = NotificationDecision(
        priority = priority,
        summary = null,
        confidence = 0.9f,
        reason = "test",
        source = DecisionSource.HARD_RULE,
        action = ActionDirective.KEEP
    )

    private fun queuedItem(
        packageName: String = "com.tencent.mm",
        appName: String = "微信",
        title: String = "Alex",
        body: String,
        priority: Priority = Priority.NORMAL,
        subText: String? = null
    ): EarQueuedItem {
        val notification = testNotification(
            status = ObservationStatus.PARTIAL,
            packageName = packageName,
            title = title,
            body = body
        ).copy(
            appName = appName,
            subText = subText
        )
        val filtered = EarBriefingFilter.filter(
            notification = notification,
            decision = decision(priority),
            config = EarBriefingConfig(enabled = true)
        )
        assertTrue("Expected candidate to be accepted: $filtered", filtered is EarFilterOutcome.Accepted)
        return EarQueuedItem(
            candidate = (filtered as EarFilterOutcome.Accepted).candidate,
            enqueuedAtMillis = 1_000L
        )
    }

    @Test
    fun normalPriorityColdLocalModelSpeaksLearningTemplateInsteadOfStayingSilent() = runTest {
        val translator = EarTranslator(
            localEngine = FakeEngine(isReady = true, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )
        val item = queuedItem(body = "明天下午两点在会议室开项目例会")
        val config = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            playbackMode = EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH
        )

        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { config }
        )
        assertNotNull("Untranslatable messages must still be announced", planned)
        planned!!
        assertEquals(TranslationSource.L0_LEARNING_TEMPLATE.name, planned.sourceName)
        assertEquals("You have a meeting update on WeChat. Please check the time.", planned.script.englishSpeech)
        assertTrue(planned.script.isLearningMode)
        assertEquals(3, planned.script.segments.size)
        assertTrue(EarLanguageGuard.isSafeEnglishSpeech(planned.script.englishSpeech))
        assertNull("The Chinese original must never be spoken as a fallback", planned.script.chineseHintSpeech)

        // Classic non-learning mode retains the translation-unavailable notice.
        val classicPlanned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { config.copy(learningModeEnabled = false) }
        )
        assertNotNull(classicPlanned)
        assertEquals("L0_TRANSLATION_UNAVAILABLE_NOTICE", classicPlanned!!.sourceName)
        assertEquals("New message from Alex on WeChat. Translation is unavailable.", classicPlanned.script.englishSpeech)
    }

    @Test
    fun modelExceptionsAndUnparseableOutputStillProduceEnglishTemplate() = runTest {
        val failures: List<suspend (String) -> String> = listOf(
            { throw IllegalStateException("LiteRtLmJniException: rendered string does not start with previous") },
            { "<think>" }
        )
        for (onFreeform in failures) {
            val translator = EarTranslator(
                localEngine = FakeEngine(onFreeform = onFreeform),
                inferenceScheduler = InferenceScheduler(),
                remoteConfig = MutableStateFlow(RemoteAiConfig()),
                remoteTransport = NoopTransport,
                corpusCache = EmptyCorpusCache
            )
            val planned = EarBriefingScriptPlanner.prepare(
                item = queuedItem(body = "快递已经放在门口了，记得拿"),
                translator = translator,
                latestConfigProvider = { EarBriefingConfig(enabled = true) }
            )
            assertNotNull(planned)
            assertEquals(TranslationSource.L0_LEARNING_TEMPLATE.name, planned!!.sourceName)
            assertTrue(EarLanguageGuard.isSafeEnglishSpeech(planned.script.englishSpeech))
        }
    }

    @Test
    fun hiddenContentCandidateSpeaksContentFreeNoticeWithoutCallingModel() = runTest {
        val translator = EarTranslator(
            localEngine = FakeEngine(onFreeform = { error("model must not be called") }),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )
        val notification = testNotification(
            status = ObservationStatus.REDACTED,
            packageName = "com.tencent.mm",
            title = "Alex",
            body = "你收到了一条消息"
        )
        val filtered = EarBriefingFilter.filter(notification, decision(Priority.NORMAL), EarBriefingConfig(enabled = true))
        val candidate = (filtered as EarFilterOutcome.Accepted).candidate
        val planned = EarBriefingScriptPlanner.prepare(
            item = EarQueuedItem(candidate = candidate, enqueuedAtMillis = 1_000L),
            translator = translator,
            latestConfigProvider = { EarBriefingConfig(enabled = true) }
        )
        assertNotNull(planned)
        assertEquals(TranslationSource.L0_HIDDEN_CONTENT_NOTICE.name, planned!!.sourceName)
        assertEquals(
            "New message from Alex on WeChat. Check your phone for details.",
            planned.script.englishSpeech
        )
    }
    @Test
    fun highPriorityUnavailableTranslationUsesPureEnglishTemplateWithNoChineseHint() = runTest {
        val translator = EarTranslator(
            localEngine = FakeEngine(isReady = true, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )
        val item = queuedItem(
            title = "Alex",
            body = "紧急：服务器告警请立刻处理",
            priority = Priority.HIGH
        )
        val config = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            playbackMode = EarPlaybackMode.ENGLISH_ONLY
        )

        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { config }
        )
        assertNotNull(planned)
        assertEquals(TranslationSource.L0_LEARNING_TEMPLATE.name, planned!!.sourceName)
        assertEquals(
            "You have an important message from Alex on WeChat. Please check your phone.",
            planned.script.englishSpeech
        )
        assertNull(planned.script.chineseHintSpeech)
        assertFalse(EarLanguageGuard.containsCjk(planned.script.englishSpeech))
    }

    @Test
    fun switchingToEnglishOnlyMidTranslationPreventsChineseHintFromBeingSpoken() = runTest {
        var currentConfig = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            playbackMode = EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH
        )
        val translator = EarTranslator(
            localEngine = FakeEngine(
                isReady = true,
                isLoaded = true,
                onFreeform = {
                    // Simulate user toggling playback mode to ENGLISH_ONLY while local LLM is running.
                    currentConfig = currentConfig.copy(playbackMode = EarPlaybackMode.ENGLISH_ONLY)
                    "SENTENCE: Are you coming home for dinner tonight?\nPHRASES: coming home | for dinner"
                }
            ),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )

        val item = queuedItem(body = "今晚回家吃晚饭吗")
        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { currentConfig }
        )
        assertNotNull(planned)
        assertEquals("Are you coming home for dinner tonight?", planned!!.script.englishSpeech)
        assertEquals(3, planned.script.segments.size)
        assertEquals(listOf("coming home", "for dinner"), planned.script.keyPhrases)
        assertNull(
            "Chinese hint MUST be stripped when user switches to ENGLISH_ONLY mid-translation",
            planned.script.chineseHintSpeech
        )
    }

    @Test
    fun endToEndTruncatedChineseNotificationProducesCompleteEnglishWithoutChineseInEnglishOnlyMode() = runTest {
        val translator = EarTranslator(
            localEngine = FakeEngine(
                isReady = true,
                isLoaded = true,
                onFreeform = { prompt ->
                    assertTrue("Expected title context in prompt", prompt.contains("Project Sync"))
                    assertTrue("Expected subText context in prompt", prompt.contains("Work"))
                    "Incomplete message from Alex on WeChat about updating the meeting schedule."
                }
            ),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )
        val item = queuedItem(
            title = "Project Sync",
            subText = "Work",
            body = "明天上午的评审会议需要调整一下时间，请确认..."
        )
        assertTrue(item.candidate.truncation.isTruncated)

        val config = EarBriefingConfig(
            enabled = true,
            playbackMode = EarPlaybackMode.ENGLISH_ONLY
        )
        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { config }
        )
        assertNotNull(planned)
        assertEquals("L1_LOCAL_TRUNCATED_COMPLETION", planned!!.sourceName)
        assertEquals(
            "Incomplete message from Alex on WeChat about updating the meeting schedule.",
            planned.script.englishSpeech
        )
        assertNull(planned.script.chineseHintSpeech)
        assertFalse(EarLanguageGuard.containsCjk(planned.script.englishSpeech))
    }

    @Test
    fun endToEndTruncatedChineseNotificationColdModelDegradesToPureEnglishTemplate() = runTest {
        val translator = EarTranslator(
            localEngine = FakeEngine(isReady = true, isLoaded = false),
            inferenceScheduler = InferenceScheduler(),
            remoteConfig = MutableStateFlow(RemoteAiConfig()),
            remoteTransport = NoopTransport,
            corpusCache = EmptyCorpusCache
        )
        val item = queuedItem(
            packageName = "com.android.mms",
            appName = "信息",
            title = "顺丰速运",
            body = "您的快递已到达小区西门快递柜（请于今日"
        )
        assertTrue(item.candidate.truncation.isTruncated)

        val config = EarBriefingConfig(
            enabled = true,
            playbackMode = EarPlaybackMode.ENGLISH_ONLY
        )
        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { config }
        )
        assertNotNull(planned)
        assertEquals("L0_TRUNCATED_FALLBACK", planned!!.sourceName)
        assertEquals("Incomplete message from SMS about a parcel locker.", planned.script.englishSpeech)
        assertNull(planned.script.chineseHintSpeech)
        assertFalse(EarLanguageGuard.containsCjk(planned.script.englishSpeech))
    }
}
