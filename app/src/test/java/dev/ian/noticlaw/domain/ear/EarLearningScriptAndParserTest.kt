package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarLearningScriptAndParserTest {

    @Test
    fun parsesTwoLineSentenceAndPhrasesAndRejectsCjkOrPlaceholders() {
        val raw = """
            <think>simplifying for A2-B1</think>
            SENTENCE: Your package is ready to pick up. Please get it before 8 PM.
            PHRASES: ready to | pick up | before 8 PM
        """.trimIndent()
        val parsed = EarLearningRewriteParser.parse(raw)
        assertNotNull(parsed)
        assertEquals("Your package is ready to pick up. Please get it before 8 PM.", parsed!!.sentence)
        assertEquals(listOf("ready to", "pick up", "before 8 PM"), parsed.keyPhrases)

        val jsonRaw = """```json
            {"sentence": "Your food is on the way.", "phrases": ["on the way"]}
        ```""".trimIndent()
        val fromJson = EarLearningRewriteParser.parse(jsonRaw)
        assertNotNull(fromJson)
        assertEquals("Your food is on the way.", fromJson!!.sentence)
        assertEquals(listOf("on the way"), fromJson.keyPhrases)

        // Mixed CJK must be rejected.
        assertNull(EarLearningRewriteParser.parse("SENTENCE: Your 快递 is ready."))
        // Leaked redaction placeholders must be rejected.
        assertNull(EarLearningRewriteParser.parse("SENTENCE: Please call [PHONE] about your order."))
        // Truncated mode rejects echoed trailing ellipsis.
        assertNull(
            EarLearningRewriteParser.parse(
                "SENTENCE: Your flight is delayed...",
                rejectTrailingEllipsis = true
            )
        )
    }

    @Test
    fun buildsNormalPauseSlowKeyPhraseLearningStructureAndRespectsSettings() {
        val defaultConfig = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            speechRate = 1.0f,
            slowSpeechRate = 0.78f,
            normalRepeatCount = 1,
            slowRepeatCount = 1,
            repeatKeyPhrases = true,
            keyPhraseRepeatCount = 1,
            pauseBetweenPassesMillis = 700L
        )
        val script = EarLearningScriptBuilder.build(
            englishSpeech = "Your package is ready to pick up.",
            chineseHintSpeech = null,
            keyPhrases = listOf("ready to", "pick up"),
            config = defaultConfig
        )

        assertTrue(script.isLearningMode)
        assertEquals(3, script.segments.size)
        assertEquals(SpeechSegmentKind.NORMAL, script.segments[0].kind)
        assertEquals(1.0f, script.segments[0].speedMultiplier, 0.001f)
        assertEquals(700L, script.segments[0].pauseAfterMillis)

        assertEquals(SpeechSegmentKind.SLOW, script.segments[1].kind)
        assertEquals(0.78f, script.segments[1].speedMultiplier, 0.001f)
        assertEquals(700L, script.segments[1].pauseAfterMillis)

        assertEquals(SpeechSegmentKind.KEY_PHRASE, script.segments[2].kind)
        assertEquals("Key phrases: ready to. pick up.", script.segments[2].text)
        assertEquals(0L, script.segments[2].pauseAfterMillis)

        // Custom config: 2x normal, 0x slow, no key phrases.
        val customConfig = defaultConfig.copy(
            normalRepeatCount = 2,
            slowRepeatCount = 0,
            repeatKeyPhrases = false
        )
        val customScript = EarLearningScriptBuilder.build(
            englishSpeech = "Your food is on the way.",
            chineseHintSpeech = null,
            keyPhrases = listOf("on the way"),
            config = customConfig
        )
        assertEquals(2, customScript.segments.size)
        assertTrue(customScript.segments.all { it.kind == SpeechSegmentKind.NORMAL })
        assertEquals(700L, customScript.segments[0].pauseAfterMillis)
        assertEquals(0L, customScript.segments[1].pauseAfterMillis)
    }

    @Test
    fun languageGuardRejectsAnySegmentContainingCjk() {
        val unsafeScript = SpokenBriefingScript(
            englishSpeech = "Your package is ready.",
            segments = listOf(
                SpeechSegment(text = "Your package is ready."),
                SpeechSegment(text = "Key phrase: 取件.")
            ),
            isLearningMode = true
        )
        assertNull(EarLanguageGuard.enforcePlaybackMode(unsafeScript, EarPlaybackMode.ENGLISH_ONLY))
    }

    @Test
    fun learningFallbackTemplatesAlwaysProduceNaturalEnglishWithoutCjk() {
        val delivery = EarBriefingCandidate(
            notificationKey = "k1",
            packageName = "com.android.mms",
            appName = "信息",
            conversationKey = "sms|sf",
            sender = "顺丰",
            sanitizedText = "您的快递已到达丰巢快递柜",
            briefChineseSummary = "您的快递已到达丰巢快递柜",
            chargeAlert = null,
            priority = Priority.NORMAL,
            postedAt = 1_000L
        )
        val deliveryFallback = EarTemplateFormatter.formatLearningFallback(delivery)
        assertEquals("Your package is ready to pick up at the locker.", deliveryFallback.sentence)
        assertTrue("pick up" in deliveryFallback.keyPhrases)
        assertFalse(EarLanguageGuard.containsCjk(deliveryFallback.sentence))

        val genericHigh = delivery.copy(
            packageName = "com.tencent.mm",
            appName = "微信",
            sender = "Alex",
            sanitizedText = "赶紧看下线上的情况",
            priority = Priority.HIGH
        )
        val genericFallback = EarTemplateFormatter.formatLearningFallback(genericHigh)
        assertEquals(
            "You have an important message from Alex on WeChat. Please check your phone.",
            genericFallback.sentence
        )
        assertFalse(EarLanguageGuard.containsCjk(genericFallback.sentence))
    }
}
