package dev.ian.noticlaw.forward

enum class ForwardQueueState {
    /** Waiting for, or inside, a WorkManager run. */
    PENDING,

    /** Quick retries ran out; waits for the next recovery round. */
    PARKED,
    SENT,

    /** Gave up or rejected permanently; kept for a manual retry until pruned. */
    FAILED,

    /** Skipped on purpose (forwarding switched off, phone in use). */
    DROPPED
}

data class ForwardQueueItem(
    val id: Long = 0,
    val auditId: Long,
    val target: ForwardTargetType,
    val message: ForwardMessage,
    val contentHash: String = message.contentHash,
    val notificationKey: String? = message.notificationKey,
    val highPriority: Boolean = false,
    val state: ForwardQueueState = ForwardQueueState.PENDING,
    val attempts: Int = 0,
    val rounds: Int = 0,
    val nextAttemptAt: Long,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val lastError: String? = null
) {
    override fun toString(): String =
        "ForwardQueueItem(id=$id, target=$target, state=$state, attempts=$attempts, rounds=$rounds)"
}

data class ForwardQueueCounts(
    val pending: Int = 0,
    val parked: Int = 0,
    val failed: Int = 0
) {
    val waiting: Int get() = pending + parked
}

/** Persistence for [ForwardRetryQueue]; Room in the app, in-memory in tests. */
interface ForwardQueueStore {
    suspend fun insert(item: ForwardQueueItem): Long
    suspend fun update(item: ForwardQueueItem)
    suspend fun get(id: Long): ForwardQueueItem?
    suspend fun findByHash(contentHash: String, target: ForwardTargetType, since: Long): List<ForwardQueueItem>
    suspend fun inStates(states: Set<ForwardQueueState>): List<ForwardQueueItem>
    suspend fun deleteUpdatedBefore(states: Set<ForwardQueueState>, cutoff: Long): Int
}

data class ForwardRetryPolicy(
    /** WorkManager attempts per round (quick exponential backoff from 30 s). */
    val maxWorkerAttempts: Int = 5,
    /** Rounds before giving up; the waits between rounds double. */
    val maxRounds: Int = 4,
    val firstParkDelayMillis: Long = 15 * 60_000L,
    val maxParkDelayMillis: Long = 2 * 60 * 60_000L,
    /** A message older than this is stale and no longer forwarded. */
    val maxAgeMillis: Long = 24 * 60 * 60_000L,
    val sameKeyWindowMillis: Long = ForwardDeduplicator.SAME_KEY_WINDOW_MILLIS,
    val crossSourceWindowMillis: Long = ForwardDeduplicator.CROSS_SOURCE_WINDOW_MILLIS
) {
    fun parkDelay(round: Int): Long =
        (firstParkDelayMillis shl round.coerceIn(0, 10)).coerceAtMost(maxParkDelayMillis)
}

sealed interface RetryDecision {
    data object RetrySoon : RetryDecision
    data class Parked(val nextAttemptAt: Long) : RetryDecision
    data class GaveUp(val reason: String) : RetryDecision
}

/**
 * Local outbox for forwards. Every target of every forwarded message gets a row
 * before any network work is scheduled, so a message survives process death,
 * reboots and WorkManager giving up, and is retried in widening rounds.
 *
 * The row also backs duplicate suppression across process restarts, using the
 * same windows as [ForwardDeduplicator].
 */
class ForwardRetryQueue(
    private val store: ForwardQueueStore,
    private val policy: ForwardRetryPolicy = ForwardRetryPolicy(),
    private val clock: () -> Long = System::currentTimeMillis
) {
    /** Adds the forward, or returns null when the same message is already queued or was just sent. */
    suspend fun offer(
        message: ForwardMessage,
        target: ForwardTargetType,
        auditId: Long,
        delayMillis: Long = 0L,
        highPriority: Boolean = false
    ): ForwardQueueItem? {
        val now = clock()
        val recent = store.findByHash(message.contentHash, target, now - policy.sameKeyWindowMillis)
        val duplicate = recent.any { existing ->
            existing.state != ForwardQueueState.FAILED &&
                existing.state != ForwardQueueState.DROPPED &&
                (existing.notificationKey == message.notificationKey ||
                    now - existing.createdAt < policy.crossSourceWindowMillis)
        }
        if (duplicate) return null
        val item = ForwardQueueItem(
            auditId = auditId,
            target = target,
            message = message,
            highPriority = highPriority,
            nextAttemptAt = now + delayMillis.coerceAtLeast(0L),
            createdAt = now
        )
        return item.copy(id = store.insert(item))
    }

    suspend fun get(id: Long): ForwardQueueItem? = store.get(id)

    /** Message text is dropped once delivered; the hash stays for duplicate suppression. */
    suspend fun markSent(id: Long) = transition(id) { item, now ->
        item.copy(
            state = ForwardQueueState.SENT,
            message = item.message.stripped(),
            attempts = item.attempts + 1,
            lastError = null,
            updatedAt = now
        )
    }

    suspend fun markFailed(id: Long, reason: String) = transition(id) { item, now ->
        item.copy(
            state = ForwardQueueState.FAILED,
            attempts = item.attempts + 1,
            lastError = reason,
            updatedAt = now
        )
    }

    suspend fun markDropped(id: Long, reason: String) = transition(id) { item, now ->
        item.copy(
            state = ForwardQueueState.DROPPED,
            message = item.message.stripped(),
            lastError = reason,
            updatedAt = now
        )
    }

    /** [workerAttempt] is 1-based: the attempt that just failed. */
    suspend fun onRetryableFailure(id: Long, workerAttempt: Int, reason: String): RetryDecision {
        val item = store.get(id) ?: return RetryDecision.GaveUp(reason)
        val now = clock()
        val attempted = item.copy(attempts = item.attempts + 1, lastError = reason, updatedAt = now)
        if (workerAttempt < policy.maxWorkerAttempts) {
            store.update(attempted.copy(state = ForwardQueueState.PENDING))
            return RetryDecision.RetrySoon
        }
        val nextRound = item.rounds + 1
        if (nextRound < policy.maxRounds && now - item.createdAt < policy.maxAgeMillis) {
            val nextAt = now + policy.parkDelay(item.rounds)
            store.update(
                attempted.copy(state = ForwardQueueState.PARKED, rounds = nextRound, nextAttemptAt = nextAt)
            )
            return RetryDecision.Parked(nextAt)
        }
        store.update(attempted.copy(state = ForwardQueueState.FAILED, rounds = nextRound))
        return RetryDecision.GaveUp(reason)
    }

    /**
     * Items whose work should exist now: every pending item and every parked item
     * whose wait is over (moved back to pending). Stale items are failed instead.
     */
    suspend fun dueForScheduling(): List<ForwardQueueItem> {
        val now = clock()
        return store.inStates(setOf(ForwardQueueState.PENDING, ForwardQueueState.PARKED)).mapNotNull { item ->
            when {
                now - item.createdAt >= policy.maxAgeMillis -> {
                    store.update(item.copy(state = ForwardQueueState.FAILED, lastError = EXPIRED, updatedAt = now))
                    null
                }
                item.state == ForwardQueueState.PENDING -> item
                item.nextAttemptAt <= now -> item.copy(state = ForwardQueueState.PENDING, updatedAt = now)
                    .also { store.update(it) }
                else -> null
            }
        }.sortedWith(compareByDescending<ForwardQueueItem> { it.highPriority }.thenBy { it.createdAt })
    }

    /** User-initiated: puts failed and parked items within the age limit back in line now. */
    suspend fun retryAllNow(): List<ForwardQueueItem> {
        val now = clock()
        return store.inStates(setOf(ForwardQueueState.FAILED, ForwardQueueState.PARKED))
            .filter { now - it.createdAt < policy.maxAgeMillis && it.message.body.isNotBlank() }
            .map { item ->
                item.copy(
                    state = ForwardQueueState.PENDING,
                    rounds = 0,
                    nextAttemptAt = now,
                    updatedAt = now
                ).also { store.update(it) }
            }
    }

    /** Deletes finished rows: delivered / skipped after the dedupe window, failed after the age limit. */
    suspend fun prune(): Int {
        val now = clock()
        return store.deleteUpdatedBefore(
            setOf(ForwardQueueState.SENT, ForwardQueueState.DROPPED),
            now - policy.sameKeyWindowMillis
        ) + store.deleteUpdatedBefore(setOf(ForwardQueueState.FAILED), now - policy.maxAgeMillis)
    }

    suspend fun counts(): ForwardQueueCounts {
        val items = store.inStates(
            setOf(ForwardQueueState.PENDING, ForwardQueueState.PARKED, ForwardQueueState.FAILED)
        )
        return ForwardQueueCounts(
            pending = items.count { it.state == ForwardQueueState.PENDING },
            parked = items.count { it.state == ForwardQueueState.PARKED },
            failed = items.count { it.state == ForwardQueueState.FAILED }
        )
    }

    private suspend fun transition(id: Long, change: (ForwardQueueItem, Long) -> ForwardQueueItem) {
        val item = store.get(id) ?: return
        store.update(change(item, clock()))
    }

    private fun ForwardMessage.stripped(): ForwardMessage = copy(title = null, body = "", sender = null)

    companion object {
        const val EXPIRED = "expired"
    }
}
