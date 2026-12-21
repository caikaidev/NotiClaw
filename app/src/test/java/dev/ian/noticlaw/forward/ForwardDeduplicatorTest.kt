package dev.ian.noticlaw.forward

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardDeduplicatorTest {
    private var now = 0L
    private val dedup = ForwardDeduplicator(clock = { now })

    @Test
    fun sameKeyAndContentIsDuplicate() {
        assertTrue(dedup.tryAcquire("k", "h"))
        now += 60_000
        assertFalse(dedup.tryAcquire("k", "h"))
    }

    @Test
    fun sameKeyAllowedAfterLongWindow() {
        assertTrue(dedup.tryAcquire("k", "h"))
        now += ForwardDeduplicator.SAME_KEY_WINDOW_MILLIS + 1
        assertTrue(dedup.tryAcquire("k", "h"))
    }

    @Test
    fun sameKeyDifferentContentIsNotDuplicate() {
        assertTrue(dedup.tryAcquire("k", "h1"))
        assertTrue(dedup.tryAcquire("k", "h2"))
    }

    @Test
    fun notificationAndSmsBroadcastCollapse() {
        assertTrue(dedup.tryAcquire("sbn-key", "h"))
        now += 5_000
        assertFalse(dedup.tryAcquire("sms.broadcast:1", "h"))
    }

    @Test
    fun repeatedMessageFromOtherSourceLaterIsForwarded() {
        assertTrue(dedup.tryAcquire("sbn-key", "h"))
        now += ForwardDeduplicator.CROSS_SOURCE_WINDOW_MILLIS + 1
        assertTrue(dedup.tryAcquire("sms.broadcast:2", "h"))
    }

    @Test
    fun truncatedNotificationCopyOfFullSmsIsDuplicate() {
        val full = "【美团】您的美团单车骑行卡已自动续费成功，扣款9.90元，有效期至2027-01-20。"
        assertTrue(dedup.tryAcquire("sms.broadcast:1", "full", full))
        now += 2_000
        assertFalse(dedup.tryAcquire("sbn-key", "short", "【美团】您的美团单车骑行卡已自动续费成功…"))
    }

    @Test
    fun shortPrefixIsNotTreatedAsTruncation() {
        assertTrue(dedup.tryAcquire("sms.broadcast:1", "a", "验证码123456"))
        assertTrue(dedup.tryAcquire("sbn-key", "b", "验证码"))
    }

    @Test
    fun truncationOutsideCrossSourceWindowIsForwarded() {
        val full = "【示例银行】您尾号0000的储蓄卡消费人民币25.00元，余额1,234.56元。"
        assertTrue(dedup.tryAcquire("sms.broadcast:1", "full", full))
        now += ForwardDeduplicator.CROSS_SOURCE_WINDOW_MILLIS + 1
        assertTrue(dedup.tryAcquire("sbn-key", "short", full.take(20)))
    }

    @Test
    fun boundedMemory() {
        val small = ForwardDeduplicator(clock = { now }, maxEntries = 2)
        small.tryAcquire("a", "1")
        small.tryAcquire("b", "2")
        small.tryAcquire("c", "3")
        assertTrue(small.tryAcquire("a", "1"))
    }
}
