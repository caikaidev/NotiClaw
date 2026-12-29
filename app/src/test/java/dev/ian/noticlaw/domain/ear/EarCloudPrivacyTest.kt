package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarCloudPrivacyTest {

    private fun candidate(
        packageName: String = "com.cainiao.wireless",
        appName: String? = "菜鸟",
        sender: String? = "菜鸟驿站",
        text: String = "您的包裹已到达小区驿站",
        chargeAlert: ChargeAlert? = null
    ) = EarBriefingCandidate(
        notificationKey = "k_priv",
        packageName = packageName,
        appName = appName,
        conversationKey = "$packageName|conv",
        sender = sender,
        sanitizedText = text,
        briefChineseSummary = text,
        chargeAlert = chargeAlert,
        priority = Priority.NORMAL,
        postedAt = 1_000L
    )

    @Test
    fun redactsPhonesAmountsCodesNamesAddressesEmailsAndUrlsBeforeCloud() {
        val raw = "收件人：李明，联系 13812345678，运费 ¥18.50，请送到北京市朝阳区建国路88号3栋2单元501室，单号 123456789012，详见 https://track.example.com 或 test@example.com，王先生确认。"
        val result = EarCloudRedactor.redactForCloud(raw, senderName = "李明")
        val cleaned = result.redactedText

        assertFalse("Phone leaked: $cleaned", cleaned.contains("13812345678"))
        assertFalse("Masked phone leaked: $cleaned", cleaned.contains("138****5678"))
        assertFalse("Amount leaked: $cleaned", cleaned.contains("18.50"))
        assertFalse("Name leaked: $cleaned", cleaned.contains("李明"))
        assertFalse("Honorific name leaked: $cleaned", cleaned.contains("王先生"))
        assertFalse("Address leaked: $cleaned", cleaned.contains("建国路88号"))
        assertFalse("Unit leaked: $cleaned", cleaned.contains("501室"))
        assertFalse("Order ID leaked: $cleaned", cleaned.contains("123456789012"))
        assertFalse("URL leaked: $cleaned", cleaned.contains("https://"))
        assertFalse("Email leaked: $cleaned", cleaned.contains("test@example.com"))
        assertTrue("Expected phone redacted", "phone" in result.redactedFields)
        assertTrue("Expected amount redacted", "amount" in result.redactedFields)
        assertTrue("Expected name redacted", "name" in result.redactedFields)
        assertTrue("Expected address redacted", "address" in result.redactedFields)
    }

    @Test
    fun blocksVerificationCodesFinancialNoticesAndPrivateChatsByDefault() {
        val otp = candidate(
            packageName = "com.example.app",
            text = "您的登录验证码为 482910，请勿泄露"
        )
        assertEquals(
            EarCloudEgressDecision.Blocked(EarSensitivityCategory.VERIFICATION_CODE),
            EarCloudSensitivityPolicy.evaluate(otp)
        )

        val charge = candidate(
            packageName = "com.sankuai.meituan",
            text = "您本次骑行已扣款6.00元",
            chargeAlert = ChargeAlert(ChargeKind.DEDUCTION, "6.00", "美团单车", "扣款")
        )
        assertEquals(
            EarCloudEgressDecision.Blocked(EarSensitivityCategory.FINANCIAL),
            EarCloudSensitivityPolicy.evaluate(charge)
        )

        val bankApp = candidate(
            packageName = "com.icbc.mobilebank",
            text = "账户变动提醒"
        )
        assertEquals(
            EarCloudEgressDecision.Blocked(EarSensitivityCategory.FINANCIAL),
            EarCloudSensitivityPolicy.evaluate(bankApp, allowPrivateChatsToCloud = true)
        )

        val wechatPrivate = candidate(
            packageName = "com.tencent.mm",
            appName = "微信",
            sender = "Mom",
            text = "今晚回家吃晚饭吗"
        )
        assertEquals(
            EarCloudEgressDecision.Blocked(EarSensitivityCategory.PRIVATE_CHAT),
            EarCloudSensitivityPolicy.evaluate(wechatPrivate, allowPrivateChatsToCloud = false)
        )
        assertEquals(
            EarCloudEgressDecision.Allowed,
            EarCloudSensitivityPolicy.evaluate(wechatPrivate, allowPrivateChatsToCloud = true)
        )

        val delivery = candidate(
            packageName = "com.cainiao.wireless",
            text = "您的快递已到达驿站，请及时取件"
        )
        assertEquals(
            EarCloudEgressDecision.Allowed,
            EarCloudSensitivityPolicy.evaluate(delivery, allowPrivateChatsToCloud = false)
        )
    }
}
