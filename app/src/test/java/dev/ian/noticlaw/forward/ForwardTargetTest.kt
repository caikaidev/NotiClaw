package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardTargetTest {
    private val message = forwardMessage().copy(simSlot = 1)

    @Test
    fun barkBody() {
        val request = BarkTarget("https://bark.example.com/", "KEY").buildRequest(message)
        assertEquals("https://bark.example.com/push", request.url)
        val json = JSONObject(request.body)
        assertEquals("KEY", json.getString("device_key"))
        assertEquals("[Messages SIM 2] 10086", json.getString("title"))
        assertEquals("Your code is 123456", json.getString("body"))
    }

    @Test
    fun webhookBody() {
        val request = WebhookTarget(" https://hook.example.com/x ").buildRequest(message)
        assertEquals("https://hook.example.com/x", request.url)
        val json = JSONObject(request.body)
        assertEquals("Your code is 123456", json.getString("body"))
        assertEquals("10086", json.getString("sender"))
        assertEquals("com.android.messaging", json.getString("package"))
        assertEquals(1, json.getInt("sim_slot"))
        assertEquals("NOTIFICATION", json.getString("source"))
    }

    @Test
    fun telegramBody() {
        val request = TelegramTarget("123:abc", "-42").buildRequest(message)
        assertEquals("https://api.telegram.org/bot123:abc/sendMessage", request.url)
        val json = JSONObject(request.body)
        assertEquals("-42", json.getString("chat_id"))
        assertEquals("[Messages SIM 2] 10086\nYour code is 123456", json.getString("text"))
    }

    private val chargeMessage = forwardMessage(body = "【美团】骑行卡自动续费，扣款9.90元", sender = "106900000000")
        .copy(charge = ChargeAlert(ChargeKind.AUTO_RENEWAL, "9.90", "美团单车", "自动续费"))

    @Test
    fun barkChargeLeadsWithAmountAndBreaksThroughFocus() {
        val json = JSONObject(BarkTarget("https://b", "K").buildRequest(chargeMessage).body)
        assertEquals("【自动续费 ¥9.90 · 美团单车】[Messages] 106900000000", json.getString("title"))
        assertEquals("timeSensitive", json.getString("level"))
        assertEquals("NotiClaw-扣费", json.getString("group"))
    }

    @Test
    fun webhookCarriesStructuredCharge() {
        val json = JSONObject(WebhookTarget("https://h").buildRequest(chargeMessage).body)
        assertEquals("high", json.getString("priority"))
        val charge = json.getJSONObject("charge")
        assertEquals("AUTO_RENEWAL", charge.getString("kind"))
        assertEquals("9.90", charge.getString("amount"))
        assertEquals("美团单车", charge.getString("merchant"))
        assertTrue(JSONObject(WebhookTarget("https://h").buildRequest(message).body).isNull("charge"))
    }

    @Test
    fun verificationCodeGetsSafetyNoticeWithoutAlteringCode() {
        val code = forwardMessage(body = "【示例】您的验证码是 482913，5分钟内有效")
        val telegram = JSONObject(TelegramTarget("1:a", "2").buildRequest(code).body).getString("text")
        assertTrue(telegram.contains("482913"))
        assertTrue(telegram.endsWith(VERIFICATION_CODE_SAFETY_NOTICE))
        val webhook = JSONObject(WebhookTarget("https://h").buildRequest(code).body)
        assertTrue(webhook.getBoolean("verification_code"))
        assertEquals("【示例】您的验证码是 482913，5分钟内有效", webhook.getString("body"))
        assertEquals(VERIFICATION_CODE_SAFETY_NOTICE, webhook.getString("safety_notice"))
    }

    @Test
    fun specialCharactersAreEscaped() {
        val tricky = forwardMessage(body = "say \"hi\"\nnew line \\ 验证码")
        val json = JSONObject(WebhookTarget("https://h").buildRequest(tricky).body)
        assertEquals("say \"hi\"\nnew line \\ 验证码", json.getString("body"))
    }

    @Test
    fun requestToStringHidesSecrets() {
        val request = TelegramTarget("SECRET", "1").buildRequest(message)
        assertTrue(!request.toString().contains("SECRET"))
    }

    @Test
    fun configBuildsOnlyConfiguredTargets() {
        val config = ForwardConfig(bark = BarkConfig(deviceKey = "k"))
        assertTrue(config.targetFor(ForwardTargetType.BARK) is BarkTarget)
        assertEquals(null, config.targetFor(ForwardTargetType.WEBHOOK))
        assertEquals(null, config.targetFor(ForwardTargetType.TELEGRAM))
    }

    @Test
    fun nonHttpsBarkAndWebhookConfigsAreRejected() {
        val insecure = ForwardConfig(
            bark = BarkConfig(serverUrl = "http://bark.example.com", deviceKey = "k"),
            webhook = WebhookConfig(url = "http://hook.example.com/x")
        )
        assertEquals(null, insecure.targetFor(ForwardTargetType.BARK))
        assertEquals(null, insecure.targetFor(ForwardTargetType.WEBHOOK))

        val schemeOnly = ForwardConfig(
            bark = BarkConfig(serverUrl = "https://", deviceKey = "k"),
            webhook = WebhookConfig(url = "https://")
        )
        assertEquals(null, schemeOnly.targetFor(ForwardTargetType.BARK))
        assertEquals(null, schemeOnly.targetFor(ForwardTargetType.WEBHOOK))
    }
}
