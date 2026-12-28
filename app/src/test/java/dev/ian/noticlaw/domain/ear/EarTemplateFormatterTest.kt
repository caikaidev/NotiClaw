package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarTemplateFormatterTest {

    @Test
    fun detectsPrimarilyEnglishText() {
        assertTrue(EarTemplateFormatter.isPrimarilyEnglish("Are you free for lunch today?"))
        assertFalse(EarTemplateFormatter.isPrimarilyEnglish("晚上回家吃饭吗？"))
        assertFalse(EarTemplateFormatter.isPrimarilyEnglish("明天 9am 开会"))
        assertFalse(EarTemplateFormatter.isPrimarilyEnglish("12345"))
    }

    @Test
    fun formatsDeterministicChargeTemplatesStandardAndMasked() {
        val deduction = ChargeAlert(
            kind = ChargeKind.DEDUCTION,
            amount = "6.00",
            merchant = "美团单车",
            matchedKeyword = "扣款"
        )
        assertEquals(
            "Charge alert: 6 yuan at Meituan Bike.",
            EarTemplateFormatter.formatChargeAlert(deduction, maskAmounts = false)
        )
        assertEquals(
            "Payment notice from Meituan Bike.",
            EarTemplateFormatter.formatChargeAlert(deduction, maskAmounts = true)
        )

        val renewal = ChargeAlert(
            kind = ChargeKind.AUTO_RENEWAL,
            amount = "15.50",
            merchant = "iCloud",
            matchedKeyword = "自动续费"
        )
        assertEquals(
            "Auto-renewal alert: 15.50 yuan at iCloud.",
            EarTemplateFormatter.formatChargeAlert(renewal, maskAmounts = false)
        )

        val ongoing = ChargeAlert(
            kind = ChargeKind.ONGOING,
            amount = null,
            merchant = "青桔单车",
            matchedKeyword = "持续计费"
        )
        assertEquals(
            "Ongoing billing alert from Qingju Bike.",
            EarTemplateFormatter.formatChargeAlert(ongoing, maskAmounts = false)
        )
    }

    @Test
    fun formatsBurstSummaryAndScriptsByMode() {
        assertEquals(
            "Multiple new messages from Alex on WeChat.",
            EarTemplateFormatter.formatBurstSummary(
                appLabel = "微信",
                sender = "Alex",
                packageName = "com.tencent.mm"
            )
        )

        val englishOnly = EarTemplateFormatter.assembleScript(
            englishBody = "Are you coming home for dinner tonight?",
            chineseSummary = "晚上回家吃饭吗",
            mode = EarPlaybackMode.ENGLISH_ONLY,
            packageName = "com.tencent.mm",
            appLabel = "微信",
            sender = "Mom"
        )
        assertEquals("WeChat from Mom: Are you coming home for dinner tonight?", englishOnly.englishSpeech)
        assertNull(englishOnly.chineseHintSpeech)

        val bilingual = EarTemplateFormatter.assembleScript(
            englishBody = "Are you coming home for dinner tonight?",
            chineseSummary = "晚上回家吃饭吗",
            mode = EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH,
            packageName = "com.tencent.mm",
            appLabel = "微信",
            sender = "Mom"
        )
        assertEquals("WeChat from Mom: Are you coming home for dinner tonight?", bilingual.englishSpeech)
        assertEquals("晚上回家吃饭吗", bilingual.chineseHintSpeech)
    }

    @Test
    fun cleansThinkingTagsAndPrefixesFromModelTranslation() {
        val raw = "<think>translating...</think>\nEnglish: \"Your package has arrived at the locker.\""
        assertEquals("Your package has arrived at the locker.", EarTranslationParser.parse(raw))
        assertNull(EarTranslationParser.parse("<think>only thoughts"))
        assertNull(EarTranslationParser.parse("纯中文输出"))
    }
}
