package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarLearningQuotaPolicyTest {

    private fun candidate(
        text: String = "今晚一起吃晚饭吗",
        priority: Priority = Priority.NORMAL,
        chargeAlert: ChargeAlert? = null
    ) = EarBriefingCandidate(
        notificationKey = "k",
        packageName = "com.tencent.mm",
        appName = "微信",
        conversationKey = "wx|a",
        sender = "Alex",
        sanitizedText = text,
        briefChineseSummary = text,
        chargeAlert = chargeAlert,
        priority = priority,
        postedAt = 1_000L
    )

    @Test
    fun enforcesDailyLimitTenAndAllowsOnlyImportantOverLimitAndResetsNextDay() {
        val config = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            dailyQuotaLimit = 10,
            templateFamiliarityDecayEnabled = false
        )
        var state = EarLearningBudgetState(dateKey = "2026-12-22", spokenCountToday = 0)
        val normal = candidate()

        repeat(10) {
            val decision = EarLearningQuotaPolicy.evaluate(normal, config, state, "2026-12-22")
            assertTrue("Expected normal item #${it + 1} allowed", decision is EarLearningQuotaDecision.Allow)
            state = EarLearningQuotaPolicy.recordSpoken(state, "2026-12-22", EarTemplateClass.NONE)
        }
        assertEquals(10, state.spokenCountToday)

        // 11th normal item is skipped.
        val overNormal = EarLearningQuotaPolicy.evaluate(normal, config, state, "2026-12-22")
        assertTrue(overNormal is EarLearningQuotaDecision.Skip)
        assertEquals(
            EarLearningQuotaRejectReason.DAILY_QUOTA_EXCEEDED,
            (overNormal as EarLearningQuotaDecision.Skip).reason
        )

        // High priority item still speaks over quota.
        val overHigh = EarLearningQuotaPolicy.evaluate(
            candidate(priority = Priority.HIGH),
            config,
            state,
            "2026-12-22"
        )
        assertTrue(overHigh is EarLearningQuotaDecision.Allow)
        assertTrue((overHigh as EarLearningQuotaDecision.Allow).bypassedQuotaAsImportant)

        // Next day resets count to 0.
        val nextDay = EarLearningQuotaPolicy.evaluate(normal, config, state, "2026-12-23")
        assertTrue(nextDay is EarLearningQuotaDecision.Allow)
        assertFalse((nextDay as EarLearningQuotaDecision.Allow).bypassedQuotaAsImportant)
    }

    @Test
    fun decaysRepetitiveDeliveryAndRoutineChargeTemplatesOnceFamiliarWhileNeverDecayingUrgentOrChat() {
        val config = EarBriefingConfig(
            enabled = true,
            learningModeEnabled = true,
            dailyQuotaLimit = 50,
            templateFamiliarityDecayEnabled = true
        )
        val delivery = candidate(text = "您的快递已到达菜鸟驿站")
        var state = EarLearningBudgetState(dateKey = "2026-12-22")

        // First 3 delivery notices speak every time (interval = 1).
        repeat(3) {
            val d = EarLearningQuotaPolicy.evaluate(delivery, config, state, "2026-12-22")
            assertTrue("Expected delivery #${it + 1} allowed", d is EarLearningQuotaDecision.Allow)
            state = EarLearningQuotaPolicy.recordSpoken(state, "2026-12-22", EarTemplateClass.DELIVERY)
        }

        // Now heardCount = 3 -> interval = 2: 4th delivery is skipped, 5th delivery speaks.
        val fourth = EarLearningQuotaPolicy.evaluate(delivery, config, state, "2026-12-22")
        assertTrue(fourth is EarLearningQuotaDecision.Skip)
        assertEquals(
            EarLearningQuotaRejectReason.TEMPLATE_FAMILIARITY_DECAYED,
            (fourth as EarLearningQuotaDecision.Skip).reason
        )
        state = fourth.updatedState

        val fifth = EarLearningQuotaPolicy.evaluate(delivery, config, state, "2026-12-22")
        assertTrue("Expected 5th delivery to speak on 1-in-2 schedule", fifth is EarLearningQuotaDecision.Allow)

        // Routine charge deduction also decays after 3 hears, while FAILED charge always speaks.
        val routineCharge = candidate(
            text = "扣款6.00元",
            priority = Priority.HIGH,
            chargeAlert = ChargeAlert(ChargeKind.DEDUCTION, "6.00", "美团单车", "扣款")
        )
        var chargeState = EarLearningBudgetState(
            dateKey = "2026-12-22",
            templateHeardCounts = mapOf(EarTemplateClass.CHARGE to 4)
        )
        val skippedRoutine = EarLearningQuotaPolicy.evaluate(routineCharge, config, chargeState, "2026-12-22")
        assertTrue(skippedRoutine is EarLearningQuotaDecision.Skip)

        val failedCharge = candidate(
            text = "扣款失败",
            priority = Priority.HIGH,
            chargeAlert = ChargeAlert(ChargeKind.FAILED, "6.00", "美团单车", "扣款失败")
        )
        val allowedFailed = EarLearningQuotaPolicy.evaluate(failedCharge, config, chargeState, "2026-12-22")
        assertTrue("Failed charge must bypass familiarity decay", allowedFailed is EarLearningQuotaDecision.Allow)
    }
}
