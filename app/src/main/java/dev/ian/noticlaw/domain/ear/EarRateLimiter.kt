package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor

enum class EarEnqueueDropReason {
    DUPLICATE,
    GLOBAL_RATE_LIMITED,
    CONVERSATION_COOLDOWN,
    EXPIRED_TTL
}

sealed interface EarEnqueueResult {
    data class Enqueued(val item: EarQueuedItem) : EarEnqueueResult
    data class CoalescedBurst(val item: EarQueuedItem) : EarEnqueueResult
    data class Dropped(val reason: EarEnqueueDropReason) : EarEnqueueResult
}

data class EarQueuedItem(
    val candidate: EarBriefingCandidate,
    val enqueuedAtMillis: Long,
    val burstSummaryEnglish: String? = null
)

/**
 * Pure in-memory rate limiter, cross-source deduplicator, same-conversation burst
 * coalescer, and bounded TTL playback queue for ear briefings.
 *
 * - Dedup window: 30s (prevents SMS broadcast + SMS notification double-speak).
 * - Burst merge: >= 3 messages in the same conversation within 10s -> one summary + 30s cooldown.
 * - Global cap: default 6 items per 60s.
 * - Queue capacity: 4 items max (evicts oldest non-HIGH on overflow).
 * - TTL: 45s (stale items are discarded rather than spoken late).
 */
class EarPlaybackQueue(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val dedupWindowMillis: Long = DEFAULT_DEDUP_WINDOW_MILLIS,
    private val burstWindowMillis: Long = DEFAULT_BURST_WINDOW_MILLIS,
    private val burstThreshold: Int = DEFAULT_BURST_THRESHOLD,
    private val conversationCooldownMillis: Long = DEFAULT_CONVERSATION_COOLDOWN_MILLIS,
    private val globalWindowMillis: Long = DEFAULT_GLOBAL_WINDOW_MILLIS
) {
    private val queue = ArrayDeque<EarQueuedItem>()
    private val recentDedupKeys = LinkedHashMap<String, Long>()
    private val conversationTimestamps = HashMap<String, ArrayDeque<Long>>()
    private val conversationCooldownUntil = HashMap<String, Long>()
    private val globalAcceptTimestamps = ArrayDeque<Long>()

    @Synchronized
    fun enqueue(
        candidate: EarBriefingCandidate,
        maxPerMinute: Int = EarBriefingConfig.DEFAULT_MAX_PER_MINUTE
    ): EarEnqueueResult {
        val now = clock()
        pruneStateLocked(now)

        if (now - candidate.postedAt > ttlMillis) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.EXPIRED_TTL)
        }

        val dedupKey = buildDedupKey(candidate)
        val lastSeen = recentDedupKeys[dedupKey]
        if (lastSeen != null && now - lastSeen <= dedupWindowMillis) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE)
        }
        recentDedupKeys[dedupKey] = now

        val cooldownUntil = conversationCooldownUntil[candidate.conversationKey]
        if (cooldownUntil != null && now < cooldownUntil && candidate.chargeAlert == null) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.CONVERSATION_COOLDOWN)
        }

        val effectiveCap = maxPerMinute.coerceAtLeast(1)
        if (globalAcceptTimestamps.size >= effectiveCap && candidate.chargeAlert == null) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.GLOBAL_RATE_LIMITED)
        }

        val convHistory = conversationTimestamps.getOrPut(candidate.conversationKey) { ArrayDeque() }
        while (convHistory.isNotEmpty() && now - convHistory.first() > burstWindowMillis) {
            convHistory.removeFirst()
        }
        convHistory.addLast(now)

        if (convHistory.size >= burstThreshold && candidate.chargeAlert == null) {
            conversationCooldownUntil[candidate.conversationKey] = now + conversationCooldownMillis
            // Replace any pending individual items from this same conversation with one summary.
            queue.removeAll { it.candidate.conversationKey == candidate.conversationKey }
            val burstEnglish = EarTemplateFormatter.formatBurstSummary(
                appLabel = candidate.appName,
                sender = candidate.sender,
                packageName = candidate.packageName
            )
            val burstItem = EarQueuedItem(
                candidate = candidate,
                enqueuedAtMillis = now,
                burstSummaryEnglish = burstEnglish
            )
            addToBoundedQueueLocked(burstItem)
            globalAcceptTimestamps.addLast(now)
            return EarEnqueueResult.CoalescedBurst(burstItem)
        }

        val item = EarQueuedItem(candidate = candidate, enqueuedAtMillis = now)
        addToBoundedQueueLocked(item)
        globalAcceptTimestamps.addLast(now)
        return EarEnqueueResult.Enqueued(item)
    }

    @Synchronized
    fun pollNextValid(): EarQueuedItem? {
        val now = clock()
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (now - next.enqueuedAtMillis <= ttlMillis && now - next.candidate.postedAt <= ttlMillis) {
                return next
            }
        }
        return null
    }

    @Synchronized
    fun clear() {
        queue.clear()
    }

    @Synchronized
    fun size(): Int = queue.size

    private fun addToBoundedQueueLocked(item: EarQueuedItem) {
        if (queue.size >= maxQueueSize) {
            val nonHighIndex = queue.indexOfFirst {
                it.candidate.priority != Priority.HIGH && it.candidate.chargeAlert == null
            }
            if (nonHighIndex >= 0) {
                queue.removeAt(nonHighIndex)
            } else {
                queue.removeFirst()
            }
        }
        queue.addLast(item)
    }

    private fun pruneStateLocked(now: Long) {
        while (queue.isNotEmpty() && now - queue.first().enqueuedAtMillis > ttlMillis) {
            queue.removeFirst()
        }
        val dedupIter = recentDedupKeys.entries.iterator()
        while (dedupIter.hasNext()) {
            if (now - dedupIter.next().value > dedupWindowMillis) {
                dedupIter.remove()
            }
        }
        while (globalAcceptTimestamps.isNotEmpty() && now - globalAcceptTimestamps.first() > globalWindowMillis) {
            globalAcceptTimestamps.removeFirst()
        }
        val cooldownIter = conversationCooldownUntil.entries.iterator()
        while (cooldownIter.hasNext()) {
            if (now >= cooldownIter.next().value) {
                cooldownIter.remove()
            }
        }
    }

    private fun buildDedupKey(candidate: EarBriefingCandidate): String {
        val contentFingerprint = ChineseCorpusProcessor.buildFingerprint(candidate.sanitizedText).take(48)
        return if (contentFingerprint.isNotEmpty()) {
            "${candidate.sender.orEmpty().lowercase()}|$contentFingerprint"
        } else {
            candidate.notificationKey
        }
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 4
        const val DEFAULT_TTL_MILLIS = 45_000L
        const val DEFAULT_DEDUP_WINDOW_MILLIS = 30_000L
        const val DEFAULT_BURST_WINDOW_MILLIS = 10_000L
        const val DEFAULT_BURST_THRESHOLD = 3
        const val DEFAULT_CONVERSATION_COOLDOWN_MILLIS = 30_000L
        const val DEFAULT_GLOBAL_WINDOW_MILLIS = 60_000L
    }
}
