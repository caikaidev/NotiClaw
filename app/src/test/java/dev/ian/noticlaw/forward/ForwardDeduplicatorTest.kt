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
    fun boundedMemory() {
        val small = ForwardDeduplicator(clock = { now }, maxEntries = 2)
        small.tryAcquire("a", "1")
        small.tryAcquire("b", "2")
        small.tryAcquire("c", "3")
        assertTrue(small.tryAcquire("a", "1"))
    }
}
