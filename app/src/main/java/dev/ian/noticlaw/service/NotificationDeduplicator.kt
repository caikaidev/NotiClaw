package dev.ian.noticlaw.service

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.notification.ObservationStatus
import java.security.MessageDigest
import java.util.Locale

enum class DeduplicationReason(val code: String) {
    EXACT_KEY_POST_TIME_REPLAY("exact_key_post_time_replay"),
    SAME_KEY_SAME_CONTENT("same_key_same_content"),
    CROSS_CHANNEL_SMS("cross_channel_sms"),
    SAME_PACKAGE_CROSS_KEY("same_package_cross_key"),
    REBIND_STALE_REPLAY("rebind_stale_replay")
}

/**
 * Privacy-safe deduplication record. Persisted entries hold only cryptographic hashes
 * and timestamps, never plaintext notification text.
 */
data class DeduplicationRecord(
    val keyHash: String,
    val packageName: String,
    val isSmsSource: Boolean,
    val postedAt: Long,
    val seenAt: Long,
    val contentHash: String,
    val observationStatus: String
)

/** Seed item converted from existing `raw_notifications` rows after app updates. */
data class RawHistorySeed(
    val notificationKey: String?,
    val packageName: String,
    val isSmsSource: Boolean,
    val content: String,
    val observationStatus: String,
    val postedAt: Long,
    val capturedAt: Long?
)

interface NotificationDeduplicatorStore {
    fun load(): List<DeduplicationRecord>
    fun save(records: List<DeduplicationRecord>)
}

class InMemoryNotificationDeduplicatorStore : NotificationDeduplicatorStore {
    private var records: List<DeduplicationRecord> = emptyList()
    override fun load(): List<DeduplicationRecord> = records
    override fun save(records: List<DeduplicationRecord>) {
        this.records = records
    }
}

/**
 * Stores only hash-only deduplication fingerprints in private SharedPreferences so
 * replays after listener rebinds, process deaths, or package updates (`MY_PACKAGE_REPLACED`)
 * are suppressed without persisting raw notification content.
 */
class SharedPrefsNotificationDeduplicatorStore(
    context: Context
) : NotificationDeduplicatorStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): List<DeduplicationRecord> {
        val raw = prefs.getString(KEY_RECORDS, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .mapNotNull(::decodeLine)
            .toList()
    }

    override fun save(records: List<DeduplicationRecord>) {
        val encoded = records.joinToString("\n", transform = ::encodeLine)
        prefs.edit { putString(KEY_RECORDS, encoded) }
    }

    private fun encodeLine(record: DeduplicationRecord): String =
        listOf(
            record.keyHash,
            record.packageName.replace('|', '_').replace('\n', ' '),
            if (record.isSmsSource) "1" else "0",
            record.postedAt.toString(),
            record.seenAt.toString(),
            record.contentHash,
            record.observationStatus.replace('|', '_').replace('\n', ' ')
        ).joinToString("|")

    private fun decodeLine(line: String): DeduplicationRecord? {
        val parts = line.split('|')
        if (parts.size < 7) return null
        val postedAt = parts[3].toLongOrNull() ?: return null
        val seenAt = parts[4].toLongOrNull() ?: return null
        return DeduplicationRecord(
            keyHash = parts[0],
            packageName = parts[1],
            isSmsSource = parts[2] == "1",
            postedAt = postedAt,
            seenAt = seenAt,
            contentHash = parts[5],
            observationStatus = parts[6]
        )
    }

    private companion object {
        const val PREFS_NAME = "notification_dedup_ledger"
        const val KEY_RECORDS = "records_v1"
    }
}

/**
 * Shared ingestion deduplicator guarding both database persistence (`raw_notifications`
 * / `audit_log`) and post-action sinks (including Ear Briefing and forwarding) against:
 * 1. Dual-channel SMS delivery (`sms.broadcast` + system messaging app notification),
 *    including sender-name mismatches and ROM-truncated notification previews.
 * 2. Rapid or identical notification reposts on the same key or across summary/child keys.
 * 3. Active status-bar notification replays after listener rebinds (`requestRebind` /
 *    `forceRebind`), process restarts, or package updates (`MY_PACKAGE_REPLACED`).
 *
 * Fail-open invariant: notifications with missing, redacted, or media-only text are only
 * deduplicated on exact `(key, postedAt)` replay so genuinely new hidden messages pass through.
 */
class NotificationDeduplicator(
    private val store: NotificationDeduplicatorStore = InMemoryNotificationDeduplicatorStore(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val exactReplayWindowMillis: Long = EXACT_REPLAY_WINDOW_MILLIS,
    private val sameKeyContentWindowMillis: Long = SAME_KEY_CONTENT_WINDOW_MILLIS,
    private val crossChannelSmsWindowMillis: Long = CROSS_CHANNEL_SMS_WINDOW_MILLIS,
    private val samePackageCrossKeyWindowMillis: Long = SAME_PACKAGE_CROSS_KEY_WINDOW_MILLIS,
    private val maxEntries: Int = MAX_ENTRIES
) {
    private data class LiveEntry(
        val record: DeduplicationRecord,
        /** In-memory only for short-window truncated-copy matching; never written to disk. */
        val normalizedBody: String? = null,
        val strippedBody: String? = null
    )

    private val entries = ArrayDeque<LiveEntry>()

    init {
        val now = clock()
        store.load()
            .filter { now - it.seenAt in 0..exactReplayWindowMillis }
            .takeLast(maxEntries)
            .forEach { entries.addLast(LiveEntry(it)) }
    }

    /**
     * Merges recent `raw_notifications` rows on startup so the first upgrade from a
     * version without persisted dedup state still suppresses replays of already-stored items.
     */
    @Synchronized
    fun seedFromRawHistory(seeds: List<RawHistorySeed>) {
        if (seeds.isEmpty()) return
        val now = clock()
        pruneLocked(now)
        var added = false
        for (seed in seeds.asReversed()) {
            val key = seed.notificationKey?.takeIf(String::isNotBlank) ?: continue
            val seenAt = (seed.capturedAt ?: seed.postedAt).takeIf { it > 0L } ?: continue
            val age = now - seenAt
            if (age < 0L || age > exactReplayWindowMillis) continue

            val keyHash = sha256Hex(key, KEY_HASH_CHARS)
            val isNonTextual = seed.observationStatus in NON_TEXTUAL_STATUS_NAMES
            val normalized = if (isNonTextual) null else normalizeBody(seed.content)
            val stripped = if (isNonTextual) null else stripSenderPrefix(seed.content)
            val canonical = stripped ?: normalized
            val contentHash = canonical?.let { sha256Hex(it, CONTENT_HASH_CHARS) }.orEmpty()

            val exists = entries.any { existing ->
                existing.record.keyHash == keyHash &&
                    existing.record.postedAt == seed.postedAt &&
                    existing.record.contentHash == contentHash
            }
            if (!exists) {
                entries.addLast(
                    LiveEntry(
                        record = DeduplicationRecord(
                            keyHash = keyHash,
                            packageName = seed.packageName,
                            isSmsSource = seed.isSmsSource,
                            postedAt = seed.postedAt,
                            seenAt = seenAt,
                            contentHash = contentHash,
                            observationStatus = seed.observationStatus
                        ),
                        normalizedBody = normalized,
                        strippedBody = stripped
                    )
                )
                added = true
            }
        }
        trimToMaxLocked()
        if (added) {
            persistLocked()
        }
    }

    /**
     * Atomically checks whether [notification] is a duplicate.
     * Returns `null` and records the notification when it is new; otherwise returns the
     * [DeduplicationReason] explaining why it was suppressed.
     */
    @Synchronized
    fun tryAcquire(
        notification: NormalizedNotification,
        isSmsSource: Boolean
    ): DeduplicationReason? {
        val now = clock()
        pruneLocked(now)

        val keyHash = sha256Hex(notification.key, KEY_HASH_CHARS)
        val rawBody = extractComparableBody(notification)
        val normalized = normalizeBody(rawBody)
        val stripped = stripSenderPrefix(rawBody)
        val canonical = stripped ?: normalized
        val contentHash = canonical?.let { sha256Hex(it, CONTENT_HASH_CHARS) }.orEmpty()
        val observationStatus = notification.observation.status.name

        for (existing in entries) {
            val rec = existing.record
            val age = now - rec.seenAt
            if (age < 0L) continue

            // 1. Exact (key, postedAt) replay (rebind / package update / OEM re-delivery).
            if (
                rec.keyHash == keyHash &&
                notification.postedAt > 0L &&
                rec.postedAt == notification.postedAt &&
                age <= exactReplayWindowMillis &&
                (rec.contentHash == contentHash ||
                    (contentHash.isEmpty() && rec.observationStatus == observationStatus))
            ) {
                return DeduplicationReason.EXACT_KEY_POST_TIME_REPLAY
            }

            // 2. Same key with identical non-empty content reposted within window.
            if (
                rec.keyHash == keyHash &&
                contentHash.isNotEmpty() &&
                rec.contentHash == contentHash &&
                age <= sameKeyContentWindowMillis
            ) {
                return DeduplicationReason.SAME_KEY_SAME_CONTENT
            }

            // 3. Dual-channel SMS (sms.broadcast <-> messaging app notification) within window.
            if (
                isSmsSource &&
                rec.isSmsSource &&
                rec.keyHash != keyHash &&
                age <= crossChannelSmsWindowMillis &&
                matchesCrossChannelBody(
                    contentHash = contentHash,
                    normalized = normalized,
                    stripped = stripped,
                    existing = existing,
                    allowSubstringContainment = true
                )
            ) {
                return DeduplicationReason.CROSS_CHANNEL_SMS
            }

            // 4. Same package, different key, identical or truncated body within short window
            //    (e.g. group summary + child notification or OEM double-post).
            if (
                rec.packageName == notification.packageName &&
                rec.keyHash != keyHash &&
                age <= samePackageCrossKeyWindowMillis &&
                matchesCrossChannelBody(
                    contentHash = contentHash,
                    normalized = normalized,
                    stripped = stripped,
                    existing = existing,
                    allowSubstringContainment = false
                )
            ) {
                return DeduplicationReason.SAME_PACKAGE_CROSS_KEY
            }
        }

        val record = DeduplicationRecord(
            keyHash = keyHash,
            packageName = notification.packageName,
            isSmsSource = isSmsSource,
            postedAt = notification.postedAt,
            seenAt = now,
            contentHash = contentHash,
            observationStatus = observationStatus
        )
        entries.addLast(
            LiveEntry(
                record = record,
                normalizedBody = normalized,
                strippedBody = stripped
            )
        )
        trimToMaxLocked()
        persistLocked()
        return null
    }

    private fun matchesCrossChannelBody(
        contentHash: String,
        normalized: String?,
        stripped: String?,
        existing: LiveEntry,
        allowSubstringContainment: Boolean
    ): Boolean {
        if (contentHash.isNotEmpty() && existing.record.contentHash == contentHash) {
            return true
        }
        val candidatesA = listOfNotNull(stripped, normalized).distinct()
        val candidatesB = listOfNotNull(existing.strippedBody, existing.normalizedBody).distinct()
        for (a in candidatesA) {
            for (b in candidatesB) {
                if (a == b) return true
                if (isTruncatedCopy(a, b, allowSubstringContainment)) return true
            }
        }
        return false
    }

    private fun pruneLocked(now: Long) {
        while (entries.isNotEmpty()) {
            val age = now - entries.first().record.seenAt
            if (age > exactReplayWindowMillis || age < 0L) {
                entries.removeFirst()
            } else {
                break
            }
        }
    }

    private fun trimToMaxLocked() {
        while (entries.size > maxEntries) {
            entries.removeFirst()
        }
    }

    private fun persistLocked() {
        runCatching {
            store.save(entries.map(LiveEntry::record))
        }
    }

    companion object {
        const val EXACT_REPLAY_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
        const val SAME_KEY_CONTENT_WINDOW_MILLIS = 10 * 60 * 1000L
        const val CROSS_CHANNEL_SMS_WINDOW_MILLIS = 60 * 1000L
        const val SAME_PACKAGE_CROSS_KEY_WINDOW_MILLIS = 30 * 1000L
        const val REBIND_GRACE_WINDOW_MILLIS = 10 * 1000L
        const val REBIND_STALE_POST_AGE_MILLIS = 60 * 1000L
        const val MAX_ENTRIES = 256
        const val MIN_TRUNCATED_CHARS = 10

        private const val KEY_HASH_CHARS = 16
        private const val CONTENT_HASH_CHARS = 24
        private const val MAX_NORMALIZED_CHARS = 500
        private val COUNT_PREFIX_REGEX = Regex("""^\[\d+\s*条]\s*""")
        private val SENDER_PREFIX_REGEX = Regex("""^[^\s:：]{1,16}\s*[:：]\s*(.+)$""")
        private val IGNORED_CHARS = Regex("""[\s\u2026.,!?;:，。！？；：、'"“”‘’()（）\[\]【】]|\.\.\.""")
        private val URL_SCHEMES = setOf("http", "https")
        private val NON_TEXTUAL_STATUSES = setOf(
            ObservationStatus.REDACTED,
            ObservationStatus.MEDIA_ONLY,
            ObservationStatus.EMPTY,
            ObservationStatus.STRUCTURE_ONLY
        )
        private val NON_TEXTUAL_STATUS_NAMES = NON_TEXTUAL_STATUSES.map(ObservationStatus::name).toSet()

        /**
         * Returns true when a notification arrives right after `onListenerConnected()`
         * carrying a `postTime` significantly older than the bind time — a classic
         * system/OEM replay of an already-sitting status-bar notification after rebind
         * or package update.
         */
        fun isStaleRebindReplay(
            postedAt: Long,
            listenerConnectedAt: Long,
            now: Long
        ): Boolean {
            if (listenerConnectedAt <= 0L || postedAt <= 0L) return false
            val sinceConnected = now - listenerConnectedAt
            if (sinceConnected !in 0L..REBIND_GRACE_WINDOW_MILLIS) return false
            return listenerConnectedAt - postedAt > REBIND_STALE_POST_AGE_MILLIS
        }

        internal fun extractComparableBody(notification: NormalizedNotification): String {
            if (
                !notification.observation.textAvailable ||
                notification.observation.status in NON_TEXTUAL_STATUSES
            ) {
                return ""
            }
            val lastMessage = notification.messages
                .lastOrNull { !it.text.isNullOrBlank() }
                ?.text
                ?.trim()
            if (!lastMessage.isNullOrEmpty()) return lastMessage
            notification.bigText?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
            notification.body?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
            notification.textLines.lastOrNull(String::isNotBlank)?.trim()?.let { return it }
            notification.summaryText?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
            notification.subText?.trim()?.takeIf(String::isNotEmpty)?.let { return it }
            return ""
        }

        internal fun normalizeBody(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val withoutCount = COUNT_PREFIX_REGEX.replace(raw.trim(), "").trim()
            val cleaned = withoutCount
                .replace(IGNORED_CHARS, "")
                .lowercase(Locale.ROOT)
                .take(MAX_NORMALIZED_CHARS)
            return cleaned.takeIf(String::isNotEmpty)
        }

        internal fun stripSenderPrefix(rawOrNormalized: String?): String? {
            if (rawOrNormalized.isNullOrBlank()) return null
            val trimmed = COUNT_PREFIX_REGEX.replace(rawOrNormalized.trim(), "").trim()
            val match = SENDER_PREFIX_REGEX.matchEntire(trimmed) ?: return null
            val prefix = trimmed.substringBefore(':').substringBefore('：').trim().lowercase(Locale.ROOT)
            if (prefix in URL_SCHEMES) return null
            val remainder = normalizeBody(match.groupValues[1]) ?: return null
            return remainder.takeIf { it.length >= 6 }
        }

        internal fun isTruncatedCopy(
            a: String,
            b: String,
            allowSubstringContainment: Boolean
        ): Boolean {
            if (a == b) return true
            val (shorter, longer) = if (a.length <= b.length) a to b else b to a
            if (shorter.length < MIN_TRUNCATED_CHARS) return false
            if (longer.startsWith(shorter)) return true
            return allowSubstringContainment && longer.contains(shorter)
        }

        internal fun sha256Hex(value: String, chars: Int): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(Charsets.UTF_8))
            val full = digest.joinToString("") { "%02x".format(it) }
            return full.take(chars)
        }
    }
}
