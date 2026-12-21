package dev.ian.noticlaw.forward

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardRetryQueueTest {
    private var now = 1_000_000L
    private val store = InMemoryForwardQueueStore()
    private val policy = ForwardRetryPolicy(
        maxWorkerAttempts = 3,
        maxRounds = 3,
        firstParkDelayMillis = 60_000L,
        maxParkDelayMillis = 100_000L,
        maxAgeMillis = 3_600_000L
    )
    private val queue = ForwardRetryQueue(store, policy) { now }
    private val message = forwardMessage(body = "【美团】骑行卡自动续费，扣款9.90元").copy(notificationKey = "sbn-1")

    @Test
    fun offerPersistsBeforeAnyNetworkWork() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, auditId = 7, delayMillis = 5_000)
        assertNotNull(item)
        assertEquals(ForwardQueueState.PENDING, store.get(item!!.id)?.state)
        assertEquals(now + 5_000, item.nextAttemptAt)
        assertEquals(1, queue.counts().pending)
    }

    @Test
    fun sameMessageAndKeyIsDeduplicatedAcrossRestarts() = runTest {
        assertNotNull(queue.offer(message, ForwardTargetType.BARK, 1))
        // A new queue over the same store models a process restart.
        val restarted = ForwardRetryQueue(store, policy) { now }
        now += 5 * 60_000L
        assertNull(restarted.offer(message, ForwardTargetType.BARK, 2))
        assertNotNull("other targets are independent", restarted.offer(message, ForwardTargetType.WEBHOOK, 2))
    }

    @Test
    fun otherSourceIsDuplicateOnlyWithinShortWindow() = runTest {
        assertNotNull(queue.offer(message, ForwardTargetType.BARK, 1))
        now += 5_000
        assertNull(queue.offer(message.copy(notificationKey = "sms.broadcast:1"), ForwardTargetType.BARK, 2))
        now += ForwardDeduplicator.CROSS_SOURCE_WINDOW_MILLIS
        assertNotNull(
            "a genuinely repeated charge later is forwarded again",
            queue.offer(message.copy(notificationKey = "sms.broadcast:2"), ForwardTargetType.BARK, 3)
        )
    }

    @Test
    fun failedItemsDoNotBlockANewAttempt() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, 1)!!
        queue.markFailed(item.id, "HTTP 400")
        assertNotNull(queue.offer(message, ForwardTargetType.BARK, 2))
    }

    @Test
    fun retryableFailuresRetrySoonThenParkThenGiveUp() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, 1)!!
        assertEquals(RetryDecision.RetrySoon, queue.onRetryableFailure(item.id, 1, "timeout"))
        assertEquals(RetryDecision.RetrySoon, queue.onRetryableFailure(item.id, 2, "timeout"))

        val first = queue.onRetryableFailure(item.id, 3, "timeout")
        assertEquals(RetryDecision.Parked(now + 60_000L), first)
        assertEquals(ForwardQueueState.PARKED, store.get(item.id)?.state)
        assertEquals(1, queue.counts().parked)

        // Not due yet: recovery leaves it parked.
        assertTrue(queue.dueForScheduling().isEmpty())
        now += 60_000L
        val due = queue.dueForScheduling()
        assertEquals(listOf(item.id), due.map { it.id })
        assertEquals(ForwardQueueState.PENDING, store.get(item.id)?.state)

        val second = queue.onRetryableFailure(item.id, 3, "timeout")
        assertEquals("waits double, capped", RetryDecision.Parked(now + 100_000L), second)
        now += 100_000L
        queue.dueForScheduling()

        val last = queue.onRetryableFailure(item.id, 3, "HTTP 503")
        assertEquals(RetryDecision.GaveUp("HTTP 503"), last)
        val failed = store.get(item.id)!!
        assertEquals(ForwardQueueState.FAILED, failed.state)
        assertEquals("HTTP 503", failed.lastError)
        assertEquals(5, failed.attempts)
    }

    @Test
    fun pendingItemsAreRescheduledAfterProcessDeathHighPriorityFirst() = runTest {
        val normal = queue.offer(forwardMessage(body = "普通通知"), ForwardTargetType.BARK, 1)!!
        now += 1
        val charge = queue.offer(message, ForwardTargetType.BARK, 2, highPriority = true)!!
        assertEquals(listOf(charge.id, normal.id), queue.dueForScheduling().map { it.id })
    }

    @Test
    fun staleItemsExpireInsteadOfSending() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, 1)!!
        now += policy.maxAgeMillis
        assertTrue(queue.dueForScheduling().isEmpty())
        assertEquals(ForwardQueueState.FAILED, store.get(item.id)?.state)
        assertEquals(ForwardRetryQueue.EXPIRED, store.get(item.id)?.lastError)
    }

    @Test
    fun sentItemsDropTextAndArePrunedAfterDedupeWindow() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, 1)!!
        queue.markSent(item.id)
        val sent = store.get(item.id)!!
        assertEquals(ForwardQueueState.SENT, sent.state)
        assertEquals("", sent.message.body)
        assertEquals(message.contentHash, sent.contentHash)

        now += ForwardDeduplicator.SAME_KEY_WINDOW_MILLIS + 1
        assertEquals(1, queue.prune())
        assertNull(store.get(item.id))
    }

    @Test
    fun manualRetryRevivesFailedAndParkedItems() = runTest {
        val failed = queue.offer(message, ForwardTargetType.BARK, 1)!!
        queue.markFailed(failed.id, "HTTP 500")
        val parked = queue.offer(message, ForwardTargetType.WEBHOOK, 1)!!
        repeat(3) { queue.onRetryableFailure(parked.id, it + 1, "timeout") }
        assertEquals(ForwardQueueState.PARKED, store.get(parked.id)?.state)

        val revived = queue.retryAllNow()
        assertEquals(setOf(failed.id, parked.id), revived.map { it.id }.toSet())
        revived.forEach {
            assertEquals(ForwardQueueState.PENDING, it.state)
            assertEquals(now, it.nextAttemptAt)
        }
    }

    @Test
    fun droppedItemsAreNotRetried() = runTest {
        val item = queue.offer(message, ForwardTargetType.BARK, 1)!!
        queue.markDropped(item.id, "forwarding disabled")
        assertTrue(queue.retryAllNow().isEmpty())
        assertTrue(queue.dueForScheduling().isEmpty())
    }
}
