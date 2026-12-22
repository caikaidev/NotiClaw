package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedMessage
import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarBriefingFilterAndRedactionTest {

    private val defaultConfig = EarBriefingConfig(enabled = true)

    private fun decision(priority: Priority = Priority.NORMAL) = NotificationDecision(
        priority = priority,
        summary = null,
        confidence = 0.9f,
        reason = "test",
        source = DecisionSource.HARD_RULE,
        action = ActionDirective.KEEP
    )

    @Test
    fun failsOpenBySkippingIncompleteNotifications() {
        val statuses = listOf(
            ObservationStatus.REDACTED,
            ObservationStatus.EMPTY,
            ObservationStatus.STRUCTURE_ONLY,
            ObservationStatus.MEDIA_ONLY
        )
        for (status in statuses) {
            val outcome = EarBriefingFilter.filter(
                notification = testNotification(status = status, body = "Hidden content"),
                decision = decision(Priority.HIGH),
                config = defaultConfig
            )
            assertEquals(
                "Status $status must be skipped",
                EarFilterOutcome.Rejected(EarFilterRejectReason.INCOMPLETE_OBSERVATION),
                outcome
            )
        }
    }

    @Test
    fun skipsVerificationCodesByDefault() {
        val zhOtp = testNotification(
            status = ObservationStatus.COMPLETE,
            title = "Bank",
            body = "您的登录验证码为 482910，5分钟内有效。"
        )
        assertEquals(
            EarFilterOutcome.Rejected(EarFilterRejectReason.VERIFICATION_CODE),
            EarBriefingFilter.filter(zhOtp, decision(Priority.HIGH), defaultConfig)
        )

        val enOtp = testNotification(
            status = ObservationStatus.COMPLETE,
            title = "Service",
            body = "Your verification code is 739104."
        )
        assertEquals(
            EarFilterOutcome.Rejected(EarFilterRejectReason.VERIFICATION_CODE),
            EarBriefingFilter.filter(enOtp, decision(Priority.HIGH), defaultConfig)
        )
    }

    @Test
    fun acceptsChargeAlertsEvenWhenOnlyHighPriorityEnabled() {
        val chargeNotification = testNotification(
            status = ObservationStatus.COMPLETE,
            packageName = "com.android.mms",
            title = "美团单车",
            body = "【美团单车】您本次骑行已扣款6.00元。"
        )
        val outcome = EarBriefingFilter.filter(
            notification = chargeNotification,
            decision = decision(Priority.NORMAL),
            config = defaultConfig.copy(onlyHighPriority = true)
        )
        assertTrue(outcome is EarFilterOutcome.Accepted)
        val candidate = (outcome as EarFilterOutcome.Accepted).candidate
        assertNotNull(candidate.chargeAlert)
        assertEquals("6.00", candidate.chargeAlert?.amount)
        assertEquals("美团单车", candidate.chargeAlert?.merchant)
    }

    @Test
    fun filtersGroupChatsUnlessMentionedOrHighPriority() {
        val groupNotification = testNotification(
            status = ObservationStatus.COMPLETE,
            title = "Weekend Plans (8)",
            body = "Alex: Anyone free for coffee later?"
        ).copy(
            messages = listOf(
                NormalizedMessage(sender = "Alex", text = "Anyone free later?"),
                NormalizedMessage(sender = "Sam", text = "Maybe around 4pm")
            )
        )
        assertEquals(
            EarFilterOutcome.Rejected(EarFilterRejectReason.GROUP_CHAT),
            EarBriefingFilter.filter(groupNotification, decision(Priority.NORMAL), defaultConfig)
        )

        val mentioned = groupNotification.copy(
            messages = listOf(
                NormalizedMessage(sender = "Alex", text = "@我 晚上七点开会")
            )
        )
        assertTrue(
            EarBriefingFilter.filter(mentioned, decision(Priority.NORMAL), defaultConfig) is EarFilterOutcome.Accepted
        )
    }

    @Test
    fun skipsSystemNoiseAndTrivialFragments() {
        val noisyBodies = listOf("[图片]", "[表情]", "3条新消息", "好的", "嗯", "https://example.com/a/b")
        for (body in noisyBodies) {
            val outcome = EarBriefingFilter.filter(
                notification = testNotification(status = ObservationStatus.COMPLETE, title = "Alex", body = body),
                decision = decision(),
                config = defaultConfig
            )
            assertTrue("Expected '$body' to be rejected, got $outcome", outcome is EarFilterOutcome.Rejected)
        }
    }

    @Test
    fun sanitizesPiiBeforeTranslationAndTts() {
        val raw = "联系我 13812345678 或 test.user@example.com，单号 12345678901234，身份证 11010119900101123X，看 https://example.com/secret 😀"
        val cleaned = EarPiiSanitizer.sanitizeForTranslation(raw)

        assertFalse("Phone number leaked: $cleaned", cleaned.contains("13812345678"))
        assertFalse("Masked phone leaked: $cleaned", cleaned.contains("138****5678"))
        assertFalse("Email leaked: $cleaned", cleaned.contains("test.user@example.com"))
        assertFalse("Order digits leaked: $cleaned", cleaned.contains("12345678901234"))
        assertFalse("China ID leaked: $cleaned", cleaned.contains("11010119900101123X"))
        assertFalse("URL leaked: $cleaned", cleaned.contains("https://"))
        assertFalse("Emoji leaked: $cleaned", cleaned.contains("😀"))
        assertTrue(cleaned.contains("联系我"))

        assertNull(EarPiiSanitizer.sanitizeSender("13812345678"))
        assertEquals("Alex", EarPiiSanitizer.sanitizeSender("Alex 😀"))
    }

    @Test
    fun acceptsPossiblyTruncatedNotificationAndCapturesSanitizedContext() {
        val truncated = testNotification(
            status = ObservationStatus.POSSIBLY_TRUNCATED,
            packageName = "com.tencent.mm",
            title = "Release Plan",
            body = "Please check the deployment schedule for 13812345678..."
        ).copy(
            appName = "微信",
            subText = "Engineering"
        )

        val outcome = EarBriefingFilter.filter(truncated, decision(Priority.NORMAL), defaultConfig)
        assertTrue(outcome is EarFilterOutcome.Accepted)
        val candidate = (outcome as EarFilterOutcome.Accepted).candidate
        assertTrue(candidate.truncation.isTruncated)
        assertTrue(TruncationReason.TRAILING_ELLIPSIS in candidate.truncation.reasons)
        assertEquals("Release Plan", candidate.sanitizedTitle)
        assertEquals("Engineering", candidate.sanitizedContext)
        assertFalse("PII must be stripped from cleanedFragment", candidate.truncation.cleanedFragment.contains("13812345678"))
    }
}
