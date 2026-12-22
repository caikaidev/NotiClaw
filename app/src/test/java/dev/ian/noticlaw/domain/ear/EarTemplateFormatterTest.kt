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
        // Mixed Chinese + English output must be rejected so Chinese never leaks into English mode.
        assertNull(EarTranslationParser.parse("WeChat 消息：明天上午十点开会"))
        assertNull(EarTranslationParser.parse("OK 明天见"))
        assertNull(EarTranslationParser.parse("Meeting at 10am（三楼）"))
        // Truncated understanding mode rejects echoed trailing ellipsis.
        assertNull(EarTranslationParser.parse("Your flight has been delayed...", rejectTrailingEllipsis = true))
        assertEquals(
            "Incomplete message from WeChat about a flight delay.",
            EarTranslationParser.parse(
                "English briefing: \"Incomplete message from WeChat about a flight delay.\"",
                rejectTrailingEllipsis = true
            )
        )
    }

    @Test
    fun formatsTruncatedFallbackWithoutLeakingChineseOrFabricatingDetails() {
        val englishTruncated = EarBriefingCandidate(
            notificationKey = "k_en",
            packageName = "com.tencent.mm",
            appName = "微信",
            conversationKey = "com.tencent.mm|alex",
            sender = "Alex",
            sanitizedText = "The deployment schedule for Friday has been moved to...",
            briefChineseSummary = null,
            chargeAlert = null,
            priority = dev.ian.noticlaw.domain.analyzer.Priority.NORMAL,
            postedAt = 1000L,
            sanitizedTitle = "Release",
            truncation = EarTruncationDetector.detectText(
                "The deployment schedule for Friday has been moved to..."
            )
        )
        val enFallback = EarTemplateFormatter.formatTruncatedFallback(englishTruncated)
        assertTrue("Expected incomplete message prefix: $enFallback", enFallback.startsWith("Incomplete message from Alex on WeChat about "))
        assertFalse("Must never contain CJK: $enFallback", EarLanguageGuard.containsCjk(enFallback))
        assertFalse("Must not end with ellipsis: $enFallback", EarTruncationDetector.hasTrailingEllipsis(enFallback))

        val zhTopicTruncated = EarBriefingCandidate(
            notificationKey = "k_zh_topic",
            packageName = "com.android.mms",
            appName = "信息",
            conversationKey = "com.android.mms|sf",
            sender = "顺丰速运",
            sanitizedText = "您的快递已到达小区西门丰巢快递柜请于今日...",
            briefChineseSummary = "您的快递已到达小区西门丰巢快递柜请于今日...",
            chargeAlert = null,
            priority = dev.ian.noticlaw.domain.analyzer.Priority.NORMAL,
            postedAt = 1000L,
            truncation = EarTruncationDetector.detectText("您的快递已到达小区西门丰巢快递柜请于今日...")
        )
        val zhTopicFallback = EarTemplateFormatter.formatTruncatedFallback(zhTopicTruncated)
        assertEquals("Incomplete message from SMS about a parcel locker.", zhTopicFallback)
        assertFalse(EarLanguageGuard.containsCjk(zhTopicFallback))

        val zhUnknownTopicTruncated = EarBriefingCandidate(
            notificationKey = "k_zh_generic",
            packageName = "com.tencent.mm",
            appName = "微信",
            conversationKey = "com.tencent.mm|zhangsan",
            sender = "张三",
            sanitizedText = "我刚才在楼下看到了那只猫然后它突然跑进了...",
            briefChineseSummary = "我刚才在楼下看到了那只猫然后它突然跑进了...",
            chargeAlert = null,
            priority = dev.ian.noticlaw.domain.analyzer.Priority.NORMAL,
            postedAt = 1000L,
            truncation = EarTruncationDetector.detectText("我刚才在楼下看到了那只猫然后它突然跑进了...")
        )
        val zhGenericFallback = EarTemplateFormatter.formatTruncatedFallback(zhUnknownTopicTruncated)
        assertEquals("Incomplete message from WeChat. Check your phone for details.", zhGenericFallback)
        assertFalse(EarLanguageGuard.containsCjk(zhGenericFallback))
    }

    @Test
    fun formatsTranslationUnavailableNoticeStrictlyInEnglish() {
        val withSenderAndApp = EarTemplateFormatter.formatTranslationUnavailableNotice(
            packageName = "com.tencent.mm",
            appLabel = "微信",
            sender = "Alex",
            isHighPriority = true
        )
        assertEquals("Important message from Alex on WeChat. Translation is unavailable.", withSenderAndApp)

        val chineseSenderOmitted = EarTemplateFormatter.formatTranslationUnavailableNotice(
            packageName = "com.tencent.mm",
            appLabel = "微信",
            sender = "张三",
            isHighPriority = false
        )
        assertEquals("New message from WeChat. Translation is unavailable.", chineseSenderOmitted)
        assertFalse(EarLanguageGuard.containsCjk(chineseSenderOmitted))
    }
}
