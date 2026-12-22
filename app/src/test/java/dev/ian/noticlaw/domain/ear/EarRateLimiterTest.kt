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
}
