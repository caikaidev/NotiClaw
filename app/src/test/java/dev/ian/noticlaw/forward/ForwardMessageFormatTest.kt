package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardMessageFormatTest {
    private fun notification(
        title: String? = "张三",
        body: String = "晚上一起吃饭吗？",
        sender: String? = "张三",
        appName: String? = "微信",
        packageName: String = "com.tencent.mm"
    ) = ForwardMessage(
        title = title,
        body = body,
        sender = sender,
        packageName = packageName,
        appName = appName,
        timestamp = 1_000L
    )

    private val sms = ForwardMessage(
        title = "10086",
        body = "您本月话费余额为 12.30 元。",
        sender = "10086",
        packageName = SmsNotifications.PACKAGE_NAME,
        appName = "SMS",
        timestamp = 1_000L,
        simSlot = 1,
        source = ForwardSource.SMS_BROADCAST
    )

    private fun barkJson(message: ForwardMessage) =
        JSONObject(BarkTarget("https://b", "K").buildRequest(message).body)

    private fun telegramText(message: ForwardMessage) =
        JSONObject(TelegramTarget("1:a", "2").buildRequest(message).body).getString("text")

    private fun assertBarkAndTelegram(message: ForwardMessage, heading: String, body: String) {
        val bark = barkJson(message)
        assertEquals(heading, bark.getString("title"))
        assertEquals(body, bark.getString("body"))
        assertEquals("$heading\n$body", telegramText(message))
    }

    @Test
    fun ordinaryNotificationShowsAppThenOriginalTitle() {
        assertBarkAndTelegram(notification(), "[微信] 张三", "晚上一起吃饭吗？")
    }

    @Test
    fun smsShowsSmsLabelSimSlotAndSenderNumber() {
        assertBarkAndTelegram(sms, "[短信 SIM 2] 10086", "您本月话费余额为 12.30 元。")
        assertEquals("[短信] 10086", sms.copy(simSlot = null).forwardHeading())
    }

    @Test
    fun chargeLeadsWithAmountBeforeSource() {
        val charge = sms.copy(
            title = "106900000000",
            sender = "106900000000",
            body = "【美团】骑行卡自动续费，扣款9.90元",
            simSlot = 0,
            charge = ChargeAlert(ChargeKind.AUTO_RENEWAL, "9.90", "美团单车", "自动续费")
        )
        assertBarkAndTelegram(
            charge,
            "【自动续费 ¥9.90 · 美团单车】[短信 SIM 1] 106900000000",
            "【美团】骑行卡自动续费，扣款9.90元"
        )
        assertEquals("timeSensitive", barkJson(charge).getString("level"))
    }

    @Test
    fun missingAppNameFallsBackToPackageName() {
        assertEquals("[com.tencent.mm] 张三", notification(appName = null).forwardHeading())
        assertEquals("[com.tencent.mm] 张三", notification(appName = "  ").forwardHeading())
        assertEquals("[未知应用] 张三", notification(appName = null, packageName = "").forwardHeading())
    }

    @Test
    fun missingTitleFallsBackToSender() {
        assertEquals("[微信] 张三", notification(title = null).forwardHeading())
        assertEquals("[微信] 张三", notification(title = " ").forwardHeading())
    }

    @Test
    fun missingTitleAndSenderLeavesOnlySource() {
        val heading = notification(title = null, sender = null, appName = null).forwardHeading()
        assertEquals("[com.tencent.mm]", heading)
        assertFalse(heading.contains("null"))
    }

    @Test
    fun differentSenderFollowsOriginalTitle() {
        assertBarkAndTelegram(
            notification(title = "家人群", sender = "张三", body = "周末回家吃饭"),
            "[微信] 家人群 · 张三",
            "周末回家吃饭"
        )
    }

    @Test
    fun senderAlreadyInTitleIsNotRepeated() {
        assertEquals("[微信] 张三 (2条新消息)", notification(title = "张三 (2条新消息)").forwardHeading())
    }

    @Test
    fun bodyIsForwardedVerbatimWithoutSourceInfo() {
        val message = notification(body = "原文\n第二行")
        val body = barkJson(message).getString("body")
        assertEquals("原文\n第二行", body)
        assertFalse(body.contains("微信"))
    }

    @Test
    fun verificationCodeKeepsSafetyNoticeInBody() {
        val code = sms.copy(body = "【示例】您的验证码是 482913，5分钟内有效")
        assertBarkAndTelegram(
            code,
            "[短信 SIM 2] 10086",
            "【示例】您的验证码是 482913，5分钟内有效\n\n$VERIFICATION_CODE_SAFETY_NOTICE"
        )
    }

    @Test
    fun webhookFieldsStayRaw() {
        val json = JSONObject(
            WebhookTarget("https://h").buildRequest(notification(title = "家人群", appName = null)).body
        )
        assertEquals("家人群", json.getString("title"))
        assertEquals("张三", json.getString("sender"))
        assertTrue(json.isNull("app"))
        assertEquals("com.tencent.mm", json.getString("package"))
        assertEquals("晚上一起吃饭吗？", json.getString("body"))
    }
}
