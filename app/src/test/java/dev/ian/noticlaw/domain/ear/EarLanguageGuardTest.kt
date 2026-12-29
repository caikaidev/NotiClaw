package dev.ian.noticlaw.domain.ear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarLanguageGuardTest {

    @Test
    fun detectsAllCjkRangesAndFullwidthPunctuation() {
        assertTrue(EarLanguageGuard.containsCjk("晚上回家吃饭吗"))
        assertTrue(EarLanguageGuard.containsCjk("WeChat 消息：明天开会"))
        assertTrue(EarLanguageGuard.containsCjk("Hello（test）"))
        assertTrue(EarLanguageGuard.containsCjk("Meeting at 10am。"))
        assertTrue(EarLanguageGuard.containsCjk("CJK Ext A: \u3400"))
        assertTrue(EarLanguageGuard.containsCjk("Compat ideograph: \uF900"))
        assertTrue(EarLanguageGuard.containsCjk("Bopomofo: \u3105"))
        // Supplementary CJK Extension B character (U+20000)
        assertTrue(EarLanguageGuard.containsCjk("Ext B: \uD840\uDC00"))

        assertFalse(EarLanguageGuard.containsCjk("WeChat from Alex: Dinner is ready at 7 PM."))
        assertFalse(EarLanguageGuard.containsCjk("Charge alert: 6 yuan at Meituan Bike."))
    }

    @Test
    fun validatesSafeEnglishSpeechStrictly() {
        assertTrue(EarLanguageGuard.isSafeEnglishSpeech("Your package arrived at the locker."))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech(null))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech(""))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech("   "))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech("12345!"))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech("OK 明天见"))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech("WeChat: 您的快递已送达"))
        assertFalse(EarLanguageGuard.isSafeEnglishSpeech("Alex（公司）: hello"))
    }

    @Test
    fun stripsCjkCharsForDefenseInDepth() {
        assertEquals("WeChat Alex", EarLanguageGuard.stripCjkChars("WeChat 消息 Alex"))
        assertEquals("", EarLanguageGuard.stripCjkChars("纯中文内容。"))
        assertEquals("Hello world.", EarLanguageGuard.stripCjkChars("Hello world."))
    }

    @Test
    fun enforcePlaybackModeBlocksChineseInEnglishOnlyMode() {
        val bilingualScript = SpokenBriefingScript(
            englishSpeech = "WeChat from Alex: Dinner is ready.",
            chineseHintSpeech = "晚饭准备好了"
        )

        val englishOnlyResult = EarLanguageGuard.enforcePlaybackMode(
            script = bilingualScript,
            mode = EarPlaybackMode.ENGLISH_ONLY
        )
        assertNotNull(englishOnlyResult)
        assertEquals("WeChat from Alex: Dinner is ready.", englishOnlyResult!!.englishSpeech)
        assertNull(englishOnlyResult.chineseHintSpeech)

        val bilingualResult = EarLanguageGuard.enforcePlaybackMode(
            script = bilingualScript,
            mode = EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH
        )
        assertNotNull(bilingualResult)
        assertEquals("晚饭准备好了", bilingualResult!!.chineseHintSpeech)

        // Contaminated English speech is rejected in ALL modes.
        val contaminated = SpokenBriefingScript(
            englishSpeech = "WeChat: 明天上午十点开会",
            chineseHintSpeech = null
        )
        assertNull(EarLanguageGuard.enforcePlaybackMode(contaminated, EarPlaybackMode.ENGLISH_ONLY))
        assertNull(EarLanguageGuard.enforcePlaybackMode(contaminated, EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH))
    }
}
