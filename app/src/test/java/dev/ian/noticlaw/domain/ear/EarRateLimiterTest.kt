package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EarRateLimiterTest {

    private var now = 100_000L

    private fun candidate(
        key: String,
        text: String,
        conversationKey: String = "com.tencent.mm|alex",
        sender: String? = "Alex",
        priority: Priority = Priority.NORMAL,
        postedAt: Long = now,
        chargeAlert: ChargeAlert? = null
    ) = EarBriefingCandidate(
        notificationKey = key,
        packageName = "com.tencent.mm",
        appName = "微信",
        conversationKey = conversationKey,
        sender = sender,
        sanitizedText = text,
        briefChineseSummary = text,
        chargeAlert = chargeAlert,
        priority = priority,
        postedAt = postedAt
    )

    @Test
    fun stopInvalidatesQueuedAndInFlightWorkEvenAfterReconnect() {
        val queue = EarPlaybackQueue(clock = { now })
        val beforeStop = queue.generation
        queue.enqueue(candidate("first", "Sample one"))
        val translating = checkNotNull(queue.pollNextValid())
        queue.enqueue(candidate("next", "Sample two"))
        queue.clear()
        assertNull(queue.pollNextValid())
        assertTrue(translating.generation != queue.generation)
        val incoming = candidate("new", "Another example", conversationKey = "other")
        assertEquals(
            EarEnqueueResult.Dropped(EarEnqueueDropReason.PLAYBACK_STOPPED),
            queue.enqueue(incoming, expectedGeneration = beforeStop)
        )
        assertTrue(queue.enqueue(incoming) is EarEnqueueResult.Enqueued)
        assertEquals(queue.generation, queue.pollNextValid()?.generation)
    }

    @Test
    fun deduplicatesSameMessageAcrossSourcesWithinWindow() {
        val queue = EarPlaybackQueue(clock = { now })
        val first = queue.enqueue(candidate(key = "sms_bcast", text = "快递已经放到驿站了"))
        assertTrue(first is EarEnqueueResult.Enqueued)

        now += 5_000L
        val duplicate = queue.enqueue(candidate(key = "sms_noti", text = "快递已经放到驿站了！"))
        assertEquals(EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE), duplicate)

        now += 31_000L
        val afterWindow = queue.enqueue(candidate(key = "sms_later", text = "快递已经放到驿站了"))
        assertTrue(afterWindow is EarEnqueueResult.Enqueued)
    }

    @Test
    fun coalescesSameConversationBurstAndAppliesCooldown() {
        val queue = EarPlaybackQueue(clock = { now })
        assertTrue(queue.enqueue(candidate("k1", "第一条消息")) is EarEnqueueResult.Enqueued)
        now += 2_000L
        assertTrue(queue.enqueue(candidate("k2", "第二条消息")) is EarEnqueueResult.Enqueued)
        now += 2_000L
        val third = queue.enqueue(candidate("k3", "第三条消息"))
        assertTrue(third is EarEnqueueResult.CoalescedBurst)
        assertEquals(1, queue.size())
        assertEquals(
            "Multiple new messages from Alex on WeChat.",
            (third as EarEnqueueResult.CoalescedBurst).item.burstSummaryEnglish
        )

        now += 5_000L
        val duringCooldown = queue.enqueue(candidate("k4", "第四条消息"))
        assertEquals(EarEnqueueResult.Dropped(EarEnqueueDropReason.CONVERSATION_COOLDOWN), duringCooldown)

        now += 30_000L
        val afterCooldown = queue.enqueue(candidate("k5", "冷却后的消息"))
        assertTrue(afterCooldown is EarEnqueueResult.Enqueued)
    }

    @Test
    fun enforcesGlobalRateLimitWhileAllowingChargeAlerts() {
        val queue = EarPlaybackQueue(clock = { now })
        for (i in 1..6) {
            val res = queue.enqueue(
                candidate(
                    key = "k$i",
                    text = "来自朋友的消息编号$i",
                    conversationKey = "com.tencent.mm|friend$i",
                    sender = "Friend$i"
                ),
                maxPerMinute = 6
            )
            assertTrue("Message $i should enqueue", res is EarEnqueueResult.Enqueued)
            now += 1_000L
        }

        val seventh = queue.enqueue(
            candidate(
                key = "k7",
                text = "超过每分钟限流的消息",
                conversationKey = "com.tencent.mm|friend7",
                sender = "Friend7"
            ),
            maxPerMinute = 6
        )
        assertEquals(EarEnqueueResult.Dropped(EarEnqueueDropReason.GLOBAL_RATE_LIMITED), seventh)

        val charge = queue.enqueue(
            candidate(
                key = "charge",
                text = "扣款12元",
                conversationKey = "com.android.mms|bank",
                sender = "Bank",
                priority = Priority.HIGH,
                chargeAlert = ChargeAlert(ChargeKind.DEDUCTION, "12.00", "Meituan", "扣款")
            ),
            maxPerMinute = 6
        )
        assertTrue("Charge alerts bypass soft rate cap", charge is EarEnqueueResult.Enqueued)
    }

    @Test
    fun dropsExpiredTtlItemsAndBoundsQueueCapacity() {
        val queue = EarPlaybackQueue(clock = { now }, maxQueueSize = 2, ttlMillis = 45_000L)

        // Already stale notification is dropped at enqueue time.
        val stale = queue.enqueue(candidate("stale", "过时的消息", postedAt = now - 50_000L))
        assertEquals(EarEnqueueResult.Dropped(EarEnqueueDropReason.EXPIRED_TTL), stale)

        // Bounded queue evicts oldest non-HIGH item when full.
        queue.enqueue(candidate("high", "紧急消息", conversationKey = "c1", priority = Priority.HIGH))
        queue.enqueue(candidate("normal1", "普通消息一", conversationKey = "c2", priority = Priority.NORMAL))
        queue.enqueue(candidate("normal2", "普通消息二", conversationKey = "c3", priority = Priority.NORMAL))
        assertEquals(2, queue.size())
        assertEquals("high", queue.pollNextValid()?.candidate?.notificationKey)
        assertEquals("normal2", queue.pollNextValid()?.candidate?.notificationKey)

        // Item sitting in queue past TTL is discarded on poll.
        queue.enqueue(candidate("will_expire", "稍后过期", conversationKey = "c4"))
        now += 46_000L
        assertNull(queue.pollNextValid())
        assertNotNull(queue.enqueue(candidate("fresh", "新的消息", conversationKey = "c5")))
    }

    @Test
    fun deduplicatesDualChannelSmsWithSenderMismatchAndTruncation() {
        val queue = EarPlaybackQueue(clock = { now })
        val broadcast = EarBriefingCandidate(
            notificationKey = "sms.broadcast:1000:1",
            packageName = "sms.broadcast",
            appName = "SMS",
            conversationKey = "sms.broadcast|10086",
            sender = "10086",
            sanitizedText = "您的快递已到达小区西门菜鸟驿站，请今晚八点前取件",
            briefChineseSummary = "您的快递已到达小区西门菜鸟驿站",
            chargeAlert = null,
            priority = Priority.NORMAL,
            postedAt = now
        )
        assertTrue(queue.enqueue(broadcast) is EarEnqueueResult.Enqueued)

        now += 2_000L
        val truncatedNoti = EarBriefingCandidate(
            notificationKey = "0|com.android.mms|5|null|1000",
            packageName = "com.android.mms",
            appName = "信息",
            conversationKey = "com.android.mms|菜鸟驿站",
            sender = "菜鸟驿站",
            sanitizedText = "您的快递已到达小区西门菜鸟驿站...",
            briefChineseSummary = "您的快递已到达小区西门菜鸟驿站",
            chargeAlert = null,
            priority = Priority.NORMAL,
            postedAt = now
        )
        assertEquals(
            EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE),
            queue.enqueue(truncatedNoti)
        )
    }

    @Test
    fun deduplicatesDuplicateChargeAlertsAndExactHiddenReplays() {
        val queue = EarPlaybackQueue(clock = { now })
        val alert = ChargeAlert(ChargeKind.DEDUCTION, "6.00", "美团单车", "扣款")
        val smsCharge = candidate(
            key = "sms.broadcast:1",
            text = "尾号1234扣款6.00元，商户美团单车",
            sender = "95588",
            chargeAlert = alert
        ).copy(packageName = "sms.broadcast")
        assertTrue(queue.enqueue(smsCharge) is EarEnqueueResult.Enqueued)

        now += 1_000L
        val appCharge = candidate(
            key = "0|com.bank|2",
            text = "您消费了6元美团单车",
            sender = "工商银行",
            chargeAlert = alert
        ).copy(packageName = "com.bank")
        assertEquals(
            EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE),
            queue.enqueue(appCharge)
        )

        // Hidden-content exact replay is dropped, but a new hidden message passes.
        val hiddenFirst = candidate(
            key = "0|com.tencent.mm|88",
            text = "",
            conversationKey = "com.tencent.mm|hidden_chat",
            postedAt = now
        ).copy(contentHidden = true)
        assertTrue(queue.enqueue(hiddenFirst) is EarEnqueueResult.Enqueued)
        assertEquals(
            EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE),
            queue.enqueue(hiddenFirst)
        )
        now += 1_000L
        val hiddenSecond = hiddenFirst.copy(postedAt = now)
        assertTrue(queue.enqueue(hiddenSecond) is EarEnqueueResult.Enqueued)
    }
}
