package dev.ian.noticlaw.domain.ear

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import java.util.Locale

enum class EarEnqueueDropReason {
    DUPLICATE,
    GLOBAL_RATE_LIMITED,
    CONVERSATION_COOLDOWN,
    EXPIRED_TTL,
    PLAYBACK_STOPPED
}

sealed interface EarEnqueueResult {
    data class Enqueued(val item: EarQueuedItem) : EarEnqueueResult
    data class CoalescedBurst(val item: EarQueuedItem) : EarEnqueueResult
    data class Dropped(val reason: EarEnqueueDropReason) : EarEnqueueResult
}

data class EarQueuedItem(
    val candidate: EarBriefingCandidate,
    val enqueuedAtMillis: Long,
    val burstSummaryEnglish: String? = null,
    val generation: Long = 0
)

/**
 * Pure in-memory rate limiter, cross-source deduplicator, same-conversation burst
 * coalescer, and bounded TTL playback queue for ear briefings.
 *
 * - Dedup window: 30s (prevents SMS broadcast + SMS notification double-speak,
 *   including sender mismatches, truncated previews, and duplicate charge alerts).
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
    private data class DedupEntry(
        val notificationKey: String,
        val packageName: String,
        val isSmsPackage: Boolean,
        val senderLower: String,
        val contentFingerprint: String,
        val normalizedBody: String,
        val chargeKey: String?,
        val postedAt: Long,
        val seenAt: Long
    )

    private val queue = ArrayDeque<EarQueuedItem>()
    private val recentDedupEntries = ArrayDeque<DedupEntry>()
    private val conversationTimestamps = HashMap<String, ArrayDeque<Long>>()
    private val conversationCooldownUntil = HashMap<String, Long>()
    private val globalAcceptTimestamps = ArrayDeque<Long>()

    // A stop also invalidates items already being filtered, translated or synthesized.
    @Volatile
    var generation: Long = 0
        private set

    @Synchronized
    fun enqueue(
        candidate: EarBriefingCandidate,
        maxPerMinute: Int = EarBriefingConfig.DEFAULT_MAX_PER_MINUTE,
        expectedGeneration: Long = generation
    ): EarEnqueueResult {
        if (generation != expectedGeneration) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.PLAYBACK_STOPPED)
        }
        val now = clock()
        pruneStateLocked(now)

        if (now - candidate.postedAt > ttlMillis) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.EXPIRED_TTL)
        }

        val entry = buildDedupEntry(candidate, now)
        if (isDuplicateLocked(entry, now)) {
            return EarEnqueueResult.Dropped(EarEnqueueDropReason.DUPLICATE)
        }
        recentDedupEntries.addLast(entry)
        while (recentDedupEntries.size > MAX_DEDUP_ENTRIES) {
            recentDedupEntries.removeFirst()
        }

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
                burstSummaryEnglish = burstEnglish,
                generation = generation
            )
            addToBoundedQueueLocked(burstItem)
            globalAcceptTimestamps.addLast(now)
            return EarEnqueueResult.CoalescedBurst(burstItem)
        }

        val item = EarQueuedItem(candidate = candidate, enqueuedAtMillis = now, generation = generation)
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
        generation++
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
        while (recentDedupEntries.isNotEmpty() && now - recentDedupEntries.first().seenAt > dedupWindowMillis) {
            recentDedupEntries.removeFirst()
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

    private fun isDuplicateLocked(incoming: DedupEntry, now: Long): Boolean {
        for (existing in recentDedupEntries) {
            val age = now - existing.seenAt
            if (age < 0L || age > dedupWindowMillis) continue

            // Exact replay of the same notification instance (including hidden/redacted content).
            if (
                existing.notificationKey == incoming.notificationKey &&
                incoming.postedAt > 0L &&
                existing.postedAt == incoming.postedAt
            ) {
                return true
            }

            // Duplicate deterministic charge alert across SMS broadcast and bank/SMS notification.
            if (
                incoming.chargeKey != null &&
                existing.chargeKey == incoming.chargeKey
            ) {
                return true
            }

            // Empty-text (hidden) notifications with distinct timestamps stay fail-open.
            if (incoming.contentFingerprint.isEmpty() || existing.contentFingerprint.isEmpty()) {
                continue
            }

            val crossChannelSms = incoming.isSmsPackage && existing.isSmsPackage
            if (existing.contentFingerprint == incoming.contentFingerprint) {
                if (
                    existing.packageName == incoming.packageName ||
                    existing.senderLower == incoming.senderLower ||
                    crossChannelSms ||
                    incoming.contentFingerprint.length >= CROSS_SOURCE_EXACT_MIN_CHARS
                ) {
                    return true
                }
            }

            // Truncated notification preview vs full SMS broadcast / bigText.
            if (
                existing.notificationKey != incoming.notificationKey &&
                (crossChannelSms || existing.packageName == incoming.packageName) &&
                isTruncatedCopy(incoming.normalizedBody, existing.normalizedBody, allowContainment = crossChannelSms)
            ) {
                return true
            }
        }
        return false
    }

    private fun buildDedupEntry(candidate: EarBriefingCandidate, now: Long): DedupEntry {
        val contentFingerprint = ChineseCorpusProcessor.buildFingerprint(candidate.sanitizedText).take(48)
        val normalizedBody = candidate.sanitizedText
            .replace(IGNORED_BODY_CHARS, "")
            .lowercase(Locale.ROOT)
            .take(200)
        val chargeKey = candidate.chargeAlert?.let { alert ->
            "${alert.kind.name}|${alert.amount.orEmpty().trim()}|${alert.merchant.orEmpty().trim().lowercase(Locale.ROOT)}"
        }
        return DedupEntry(
            notificationKey = candidate.notificationKey,
            packageName = candidate.packageName,
            isSmsPackage = isKnownSmsPackage(candidate.packageName),
            senderLower = candidate.sender.orEmpty().trim().lowercase(Locale.ROOT),
            contentFingerprint = contentFingerprint,
            normalizedBody = normalizedBody,
            chargeKey = chargeKey,
            postedAt = candidate.postedAt,
            seenAt = now
        )
    }

    private fun isKnownSmsPackage(packageName: String): Boolean =
        packageName in SMS_PACKAGES || packageName.contains(".mms") || packageName.contains("messaging")

    private fun isTruncatedCopy(a: String, b: String, allowContainment: Boolean): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val (shorter, longer) = if (a.length <= b.length) a to b else b to a
        if (shorter.length < MIN_TRUNCATED_CHARS) return false
        if (longer.startsWith(shorter)) return true
        return allowContainment && longer.contains(shorter)
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 4
        const val DEFAULT_TTL_MILLIS = 45_000L
        const val DEFAULT_DEDUP_WINDOW_MILLIS = 30_000L
        const val DEFAULT_BURST_WINDOW_MILLIS = 10_000L
        const val DEFAULT_BURST_THRESHOLD = 3
        const val DEFAULT_CONVERSATION_COOLDOWN_MILLIS = 30_000L
        const val DEFAULT_GLOBAL_WINDOW_MILLIS = 60_000L
        private const val MAX_DEDUP_ENTRIES = 128
        private const val MIN_TRUNCATED_CHARS = 10
        private const val CROSS_SOURCE_EXACT_MIN_CHARS = 12
        private val IGNORED_BODY_CHARS = Regex("""[\s\u2026.,!?;:，。！？；：、'"“”‘’()（）\[\]【】]|\.\.\.""")
        private val SMS_PACKAGES = setOf(
            "sms.broadcast",
            "com.android.mms",
            "com.android.mms.service",
            "com.android.messaging",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.vivo.message",
            "com.oneplus.mms",
            "com.coloros.mms"
        )
    }
}
