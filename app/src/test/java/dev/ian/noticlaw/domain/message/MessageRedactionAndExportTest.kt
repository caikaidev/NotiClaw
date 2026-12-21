package dev.ian.noticlaw.domain.message

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Synthetic phone numbers and codes only.
class MessageRedactionAndExportTest {
    private val sample = MessageSample(
        id = 1,
        source = "SMS_BROADCAST",
        packageName = "sms.broadcast",
        appName = "SMS",
        sender = "13800000000",
        title = "13800000000",
        body = "【示例】验证码 482913，请勿泄露。客服13900001111，本次扣款9.90元",
        labels = listOf(MessageLabel.VERIFICATION_CODE, MessageLabel.CHARGE),
        chargeAmount = "9.90",
        chargeMerchant = "示例",
        simSlot = 0,
        postedAt = 0L
    )

    @Test
    fun allMasksApplyByDefault() {
        val text = MessageRedactor.redact(sample.body, RedactionOptions())
        assertFalse(text.contains("482913"))
        assertTrue(text.contains("验证码 ******"))
        assertTrue(text.contains("139****1111"))
        assertFalse(text.contains("9.90"))
    }

    @Test
    fun eachMaskCanBeSwitchedOff() {
        val keepCodes = MessageRedactor.redact(sample.body, RedactionOptions(maskVerificationCodes = false))
        assertTrue(keepCodes.contains("482913"))
        val keepPhones = MessageRedactor.redact(sample.body, RedactionOptions(maskPhoneNumbers = false))
        assertTrue(keepPhones.contains("13900001111"))
        val keepAmounts = MessageRedactor.redact(sample.body, RedactionOptions(maskAmounts = false))
        assertTrue(keepAmounts.contains("9.90元"))
    }

    @Test
    fun codeBeforeKeywordIsMasked() {
        val text = MessageRedactor.redact("775120为您的登录验证码", RedactionOptions())
        assertEquals("******为您的登录验证码", text)
    }

    @Test
    fun countryCodeIsKeptWhenMaskingPhone() {
        assertEquals("+86 138****0000", MessageRedactor.maskPhone("+86 13800000000"))
    }

    @Test
    fun serviceNumberSenderStaysReadable() {
        assertEquals("10086", MessageRedactor.redactSender("10086", RedactionOptions()))
        assertEquals("138****0000", MessageRedactor.redactSender("13800000000", RedactionOptions()))
    }

    @Test
    fun jsonExportIsRedactedAndStructured() {
        val json = JSONObject(MessageSampleExportFormatter.toJson(listOf(sample), RedactionOptions()))
        assertEquals("noticlaw.message_samples.v1", json.getString("schema"))
        assertEquals(1, json.getInt("count"))
        val item = json.getJSONArray("samples").getJSONObject(0)
        assertEquals("138****0000", item.getString("sender"))
        assertEquals("**.**", item.getString("charge_amount"))
        assertEquals("verification_code", item.getJSONArray("labels").getString(0))
        assertFalse(item.getString("body").contains("482913"))
        assertEquals("1970-01-01T00:00:00Z", item.getString("posted_at"))
    }

    @Test
    fun csvExportEscapesAndNeutralizesFormulas() {
        val tricky = sample.copy(title = "=HYPERLINK(\"x\")", body = "a,b\n\"c\"")
        val csv = MessageSampleExportFormatter.toCsv(listOf(tricky), RedactionOptions(false, false, false))
        val lines = csv.removePrefix("\uFEFF").split("\r\n")
        assertTrue(lines[0].startsWith("id,source,package"))
        assertTrue(csv.contains("\"'=HYPERLINK(\"\"x\"\")\""))
        assertTrue(csv.contains("\"a,b\n\"\"c\"\"\""))
        assertTrue(csv.contains("verification_code,charge"))
    }

    @Test
    fun classifierLabelsCommonCategories() {
        assertEquals(
            listOf(MessageLabel.VERIFICATION_CODE),
            MessageClassifier.classify("您的验证码是 123456").labels
        )
        assertEquals(
            listOf(MessageLabel.LOGISTICS),
            MessageClassifier.classify("您的包裹已到驿站，请凭取件码取件").labels
        )
        val charge = MessageClassifier.classify("【美团】美团单车骑行卡自动续费，扣款9.90元")
        assertEquals(listOf(MessageLabel.CHARGE), charge.labels)
        assertEquals("9.90", charge.charge?.amount)
        assertEquals(listOf(MessageLabel.OTHER), MessageClassifier.classify("晚上一起吃饭").labels)
    }

    @Test
    fun labelCodesRoundTrip() {
        val encoded = MessageLabel.encode(listOf(MessageLabel.CHARGE, MessageLabel.VERIFICATION_CODE))
        assertEquals("verification_code,charge", encoded)
        assertEquals(listOf(MessageLabel.VERIFICATION_CODE, MessageLabel.CHARGE), MessageLabel.decode(encoded + ",unknown"))
    }
}
