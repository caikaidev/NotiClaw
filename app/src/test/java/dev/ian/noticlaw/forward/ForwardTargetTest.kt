package dev.ian.noticlaw.forward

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
        assertEquals("10086 (SIM 2)", json.getString("title"))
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
        assertEquals("10086 (SIM 2)\nYour code is 123456", json.getString("text"))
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
