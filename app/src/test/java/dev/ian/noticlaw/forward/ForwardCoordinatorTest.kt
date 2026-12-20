package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedMessage
import dev.ian.noticlaw.testNotification
import dev.ian.noticlaw.domain.message.ChargeRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ForwardCoordinatorTest {
    private class RecordingScheduler : ForwardScheduler {
        val calls = mutableListOf<Pair<ForwardTargetType, Long>>()
        val delays = mutableListOf<Long>()
        val priorities = mutableListOf<Boolean>()
        var accept = true
        override suspend fun enqueue(
            message: ForwardMessage,
            target: ForwardTargetType,
            auditId: Long,
            delayMillis: Long,
            highPriority: Boolean
        ): Boolean {
            calls += target to auditId
            delays += delayMillis
            priorities += highPriority
            return accept
        }
    }

    private val scheduler = RecordingScheduler()
    private val dedup = ForwardDeduplicator()
    private var config = ForwardConfig(
        enabled = true,
        riskAcknowledged = true,
        rule = ForwardRule(targets = setOf(ForwardTargetType.BARK, ForwardTargetType.WEBHOOK)),
        bark = BarkConfig(deviceKey = "k")
    )
    private val device = FakeDeviceStateSource()
    private val coordinator = ForwardCoordinator(
        configProvider = { config },
        matcher = ForwardRuleMatcher(DeviceStateChecker(device)),
        deduplicator = dedup,
        scheduler = scheduler
    )
    private val decision = NotificationDecision(
        priority = Priority.NORMAL,
        summary = null,
        confidence = 1f,
        reason = "",
        source = DecisionSource.DEFAULT,
        action = ActionDirective.KEEP
    )

    @Test
    fun plansOnlyConfiguredTargetsWithoutAi() = runTest {
        val plan = coordinator.plan(testNotification(), decision)
        assertEquals(listOf(ForwardTargetType.BARK), plan?.targets)
        coordinator.enqueue(plan!!, 7L)
        assertEquals(listOf(ForwardTargetType.BARK to 7L), scheduler.calls)
    }

    @Test
    fun immediateWhenPresenceConditionIsOff() = runTest {
        val plan = coordinator.plan(testNotification(), decision)
        assertEquals(0L, plan?.delayMillis)
        coordinator.enqueue(plan!!, 1L)
        assertEquals(listOf(0L), scheduler.delays)
    }

    @Test
    fun presenceConditionDelaysAndCarriesNotificationKey() {
        config = config.copy(
            rule = config.rule.copy(onlyWhenLockedOrScreenOff = true, confirmDelaySeconds = 30)
        )
        device.locked = true
        val notification = testNotification()
        val plan = coordinator.plan(notification, decision)
        assertEquals(30_000L, plan?.delayMillis)
        assertEquals(notification.key, plan?.message?.notificationKey)
    }

    @Test
    fun presenceConditionSkipsWhilePhoneIsInUse() {
        config = config.copy(rule = config.rule.copy(onlyWhenLockedOrScreenOff = true))
        assertNull(coordinator.plan(testNotification(), decision))
    }

    @Test
    fun masterSwitchOffBlocksEverything() {
        config = config.copy(enabled = false)
        assertNull(coordinator.plan(testNotification(), decision))
    }

    @Test
    fun missingRiskAcknowledgementBlocks() {
        config = config.copy(riskAcknowledged = false)
        assertNull(coordinator.plan(testNotification(), decision))
    }

    @Test
    fun repeatedNotificationIsPlannedOnce() {
        assertNotNull(coordinator.plan(testNotification(), decision))
        assertNull(coordinator.plan(testNotification(), decision))
    }

    @Test
    fun messagingStyleForwardsLatestMessageOnly() {
        val notification = testNotification().copy(
            messages = listOf(
                NormalizedMessage("Bob", "old"),
                NormalizedMessage("Bob", "new code 42")
            )
        )
        assertEquals("new code 42", coordinator.plan(notification, decision)?.message?.body)
    }

    @Test
    fun chargeMessageBypassesContentAndPresenceConditions() = runTest {
        config = config.copy(
            rule = config.rule.copy(
                keywordPattern = "never-matches",
                onlyWhenLockedOrScreenOff = true,
                confirmDelaySeconds = 60,
                minPriority = Priority.HIGH
            )
        )
        val charge = testNotification(body = "【美团】美团单车骑行卡自动续费，扣款9.90元")
        val plan = coordinator.plan(charge, decision)
        assertNotNull(plan)
        assertTrue(plan!!.highPriority)
        assertEquals(0L, plan.delayMillis)
        assertEquals("9.90", plan.message.charge?.amount)
        assertEquals("美团单车", plan.message.charge?.merchant)
        coordinator.enqueue(plan, 3L)
        assertEquals(listOf(true), scheduler.priorities)

        assertNull("other messages still follow the rule", coordinator.plan(testNotification(), decision))
    }

    @Test
    fun chargeStillRespectsSourceAppFilter() {
        config = config.copy(rule = config.rule.copy(packages = setOf("com.android.mms")))
        assertNull(coordinator.plan(testNotification(body = "自动续费，扣款9.90元"), decision))
    }

    @Test
    fun chargeIsMarkedButNotPrioritizedWhenHighPriorityIsOff() {
        config = config.copy(charge = ChargeRules(forwardHighPriority = false))
        val plan = coordinator.plan(testNotification(body = "自动续费，扣款9.90元"), decision)
        assertFalse(plan!!.highPriority)
        assertEquals("9.90", plan.message.charge?.amount)
    }

    @Test
    fun disabledChargeDetectionLeavesMessagePlain() {
        config = config.copy(charge = ChargeRules(enabled = false))
        assertNull(coordinator.plan(testNotification(body = "自动续费，扣款9.90元"), decision)?.message?.charge)
    }

    @Test
    fun queueDuplicatesAreReportedToCaller() = runTest {
        val plan = coordinator.plan(testNotification(), decision)!!
        scheduler.accept = false
        assertEquals(listOf(ForwardTargetType.BARK), coordinator.enqueue(plan, 1L))
    }

    @Test
    fun smsBroadcastAndNotificationShareContentHash() {
        val sms = ForwardMessage.from(SmsNotifications.from("10086", "code  42", 1L, 0))
        val posted = ForwardMessage.from(testNotification(body = "code 42"))
        assertEquals(sms.contentHash, posted.contentHash)
        assertEquals(ForwardSource.SMS_BROADCAST, sms.source)
        assertEquals(0, sms.simSlot)
    }
}
