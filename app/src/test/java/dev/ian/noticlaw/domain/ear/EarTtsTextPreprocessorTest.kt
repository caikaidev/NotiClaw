package dev.ian.noticlaw.domain.ear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTtsTextPreprocessorTest {

    @Test
    fun expandsCommonAbbreviationsAndUnits() {
        val out = EarTtsTextPreprocessor.preprocess(
            "Dr. Smith says check SMS ASAP, ETA 15 mins via Wi-Fi vs. 5 km walk."
        )
        assertTrue("Expected Doctor expansion: $out", out.contains("Doctor Smith"))
        assertTrue("Expected SMS expansion: $out", out.contains("S M S"))
        assertTrue("Expected ASAP expansion: $out", out.contains("as soon as possible"))
        assertTrue("Expected ETA expansion: $out", out.contains("E T A"))
        assertTrue("Expected 15 mins expansion: $out", out.contains("fifteen minutes"))
        assertTrue("Expected Wi-Fi expansion: $out", out.contains("Wi Fi"))
        assertTrue("Expected versus expansion: $out", out.contains("versus"))
        assertTrue("Expected 5 km expansion: $out", out.contains("five kilometers"))
    }

    @Test
    fun expandsCurrenciesTimesPercentagesOrdinalsAndNumbers() {
        val charge = EarTtsTextPreprocessor.preprocess(
            "Charge alert: ¥25.50 at Meituan Bike at 7:30 PM on the 21st."
        )
        assertEquals(
            "Charge alert, twenty-five point five yuan at May too wan Bike at seven thirty P M on the twenty-first.",
            charge
        )

        val usd = EarTtsTextPreprocessor.preprocess("Paid $12.05, battery 85%, temp 26°C.")
        assertTrue(usd.contains("twelve dollars and five cents"))
        assertTrue(usd.contains("eighty-five percent"))
        assertTrue(usd.contains("twenty-six degrees Celsius"))

        val time24 = EarTtsTextPreprocessor.preprocess("Meeting at 14:05 in 2026 for v2.0.4.")
        assertTrue(time24.contains("fourteen oh five"))
        assertTrue(time24.contains("in twenty twenty-six"))
        assertTrue(time24.contains("version two point zero point four"))
    }

    @Test
    fun handlesSignalAndDecorativeEmojisCleanly() {
        val alert = EarTtsTextPreprocessor.preprocess("⚠️ Payment failed! 😱🔥")
        assertEquals("Warning, Payment failed!", alert)

        val casual = EarTtsTextPreprocessor.preprocess("Dinner is ready at 7 🍜😊")
        assertEquals("Dinner is ready at seven.", casual)

        val standalone = EarTtsTextPreprocessor.preprocess("👍")
        assertEquals("Thumbs up.", standalone)

        val decorativeOnly = EarTtsTextPreprocessor.preprocess("🍜😊🎉")
        assertEquals("Congratulations.", decorativeOnly)

        val unknownEmojiOnly = EarTtsTextPreprocessor.preprocess("🍜😊")
        assertEquals("", unknownEmojiOnly)
    }

    @Test
    fun normalizesPunctuationForNaturalProsodyPauses() {
        val out = EarTtsTextPreprocessor.preprocess(
            "WeChat from Alex: Dinner is ready — come downstairs... hurry!!!"
        )
        assertEquals("We Chat from Alex, Dinner is ready, come downstairs, hurry!", out)
        assertFalse(out.contains(":"))
        assertFalse(out.contains("—"))
        assertFalse(out.contains("..."))
    }

    @Test
    fun failsOpenOnNullEmptyRedactedOrLongDigits() {
        assertEquals("", EarTtsTextPreprocessor.preprocess(null))
        assertEquals("", EarTtsTextPreprocessor.preprocess("   \n\t  "))
        assertEquals("", EarTtsTextPreprocessor.preprocess("\u200B\uFE0F***"))

        val longDigits = EarTtsTextPreprocessor.preprocess("Order 123456789012")
        assertTrue(longDigits.contains("one two three"))
        assertTrue(longDigits.endsWith("."))
    }

    @Test
    fun splitsLongTextIntoStreamingChunksRespectingSentenceAndClausePauses() {
        val short = EarTtsTextPreprocessor.splitIntoStreamingChunks("Mom says dinner is ready.")
        assertEquals(listOf("Mom says dinner is ready."), short)

        val multi = EarTtsTextPreprocessor.splitIntoStreamingChunks(
            "NotiClaw ear briefing is ready. Charge alert, twenty-five yuan at Meituan Bike."
        )
        assertEquals(2, multi.size)
        assertEquals("NotiClaw ear briefing is ready.", multi[0])
        assertEquals("Charge alert, twenty-five yuan at Meituan Bike.", multi[1])

        val longClause = EarTtsTextPreprocessor.splitIntoStreamingChunks(
            "WeChat from Alex, please remember to pick up the package from the front desk before six o'clock, and call me when you arrive home.",
            maxWordsPerChunk = 12
        )
        assertTrue("Expected multiple streaming chunks, got $longClause", longClause.size >= 2)
    }

    @Test
    fun stripsAnyStrayCjkCharactersFromEnglishTtsChannel() {
        assertEquals("", EarTtsTextPreprocessor.preprocess("纯中文测试消息。"))
        val mixed = EarTtsTextPreprocessor.preprocess("WeChat 消息: Dinner is ready")
        assertFalse("Preprocessed English text must not contain CJK: $mixed", EarLanguageGuard.containsCjk(mixed))
        assertTrue(mixed.contains("Dinner is ready"))
    }
}
