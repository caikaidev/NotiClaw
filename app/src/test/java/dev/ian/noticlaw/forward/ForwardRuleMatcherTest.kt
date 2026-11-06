package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.Priority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardRuleMatcherTest {
    private val device = FakeDeviceStateSource()
    private val matcher = ForwardRuleMatcher(DeviceStateChecker(device))
    private val base = ForwardRule(targets = setOf(ForwardTargetType.BARK))

    private fun matches(rule: ForwardRule, message: ForwardMessage = forwardMessage(), priority: Priority = Priority.NORMAL) =
        matcher.matches(rule, message, priority)

    @Test
    fun ruleWithoutTargetsNeverMatches() {
        assertFalse(matches(ForwardRule()))
    }

    @Test
    fun emptyConditionsMatchEverything() {
        assertTrue(matches(base))
    }

    @Test
    fun packageFilter() {
        assertTrue(matches(base.copy(packages = setOf("com.android.messaging"))))
        assertFalse(matches(base.copy(packages = setOf("com.other"))))
    }

    @Test
    fun senderRegexIsCaseInsensitiveAndChecksTitleToo() {
        assertTrue(matches(base.copy(senderPattern = "^100\\d+$")))
        assertFalse(matches(base.copy(senderPattern = "^95\\d+$")))
        val message = forwardMessage().copy(sender = null, title = "Bank")
        assertTrue(matches(base.copy(senderPattern = "bank"), message))
    }

    @Test
    fun keywordRegexChecksBody() {
        assertTrue(matches(base.copy(keywordPattern = "code|验证码")))
        assertFalse(matches(base.copy(keywordPattern = "invoice")))
    }

    @Test
    fun invalidRegexNeverMatches() {
        assertFalse(matches(base.copy(keywordPattern = "(")))
        assertTrue(base.copy(keywordPattern = "(").invalidPattern() != null)
    }

    @Test
    fun lockedOnlyDependsOnDeviceState() {
        val rule = base.copy(onlyWhenLockedOrScreenOff = true)
        assertFalse(matches(rule))
        device.locked = true
        assertTrue(matches(rule))
        device.locked = false
        device.interactive = false
        assertTrue(matches(rule))
    }

    @Test
    fun minimumAwayTimeRequiresKnownAbsence() {
        val rule = base.copy(onlyWhenLockedOrScreenOff = true, minAwayMinutes = 5)
        device.locked = true
        assertFalse(matches(rule))
        device.awaySince = System.currentTimeMillis() - 6 * 60_000L
        assertTrue(matches(rule))
    }

    @Test
    fun presenceOptionsAreInertWhenConditionIsOff() {
        val rule = base.copy(minAwayMinutes = 15, confirmDelaySeconds = 120)
        assertTrue(matches(rule))
        assertEquals(0L, rule.confirmDelayMillis)
        assertEquals(0L, rule.minAwayMillis)
    }

    @Test
    fun priorityThreshold() {
        val rule = base.copy(minPriority = Priority.HIGH)
        assertTrue(matches(rule, priority = Priority.HIGH))
        assertFalse(matches(rule, priority = Priority.NORMAL))
        val normal = base.copy(minPriority = Priority.NORMAL)
        assertTrue(matches(normal, priority = Priority.NORMAL))
        assertFalse(matches(normal, priority = Priority.LOW))
    }

    @Test
    fun conditionsAreAnded() {
        val rule = base.copy(senderPattern = "10086", keywordPattern = "invoice")
        assertFalse(matches(rule))
    }

    @Test
    fun verificationCodePreset() {
        val rule = base.copy(presets = setOf(ForwardPreset.VERIFICATION_CODE))
        assertTrue(matches(rule, forwardMessage("【某行】验证码 482913，5分钟内有效")))
        assertTrue(matches(rule, forwardMessage("Your verification code is 482913")))
        assertFalse(matches(rule, forwardMessage("明天一起吃饭吗")))
    }

    @Test
    fun urgentNoticePreset() {
        val rule = base.copy(presets = setOf(ForwardPreset.URGENT_NOTICE))
        assertTrue(matches(rule, forwardMessage("您的会员权益将于明日到期")))
        assertTrue(matches(rule, forwardMessage("话费欠费，号码即将停机")))
        assertTrue(matches(rule, forwardMessage("Security alert: unusual sign-in")))
        assertFalse(matches(rule, forwardMessage("周末快乐")))
    }

    @Test
    fun presetsAndKeywordAreAlternatives() {
        val rule = base.copy(
            presets = setOf(ForwardPreset.VERIFICATION_CODE),
            keywordPattern = "快递"
        )
        assertTrue(matches(rule, forwardMessage("您的快递已到")))
        assertTrue(matches(rule, forwardMessage("验证码 1234")))
        assertFalse(matches(rule, forwardMessage("hello")))
    }
}
