package dev.ian.noticlaw.forward

/**
 * Suppresses repeated forwards of one message.
 *
 * - Same notification key and same content: the app re-posted or merged the
 *   notification, so a long window applies.
 * - Different key, same content: the notification and SMS-broadcast paths saw the
 *   same message, which arrive within moments of each other, so a short window
 *   applies and a genuinely repeated message later still goes through.
 * - Different key, one text a truncated copy of the other: some ROMs shorten long
 *   SMS in the notification while the broadcast carries the full text, so the two
 *   hashes differ. Treated like the cross-source case.
 */
class ForwardDeduplicator(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sameKeyWindowMillis: Long = SAME_KEY_WINDOW_MILLIS,
    private val crossSourceWindowMillis: Long = CROSS_SOURCE_WINDOW_MILLIS,
    private val maxEntries: Int = MAX_ENTRIES
) {
    private data class Entry(val key: String, val contentHash: String)
    private data class Seen(val at: Long, val normalizedBody: String?)

    private val seen = LinkedHashMap<Entry, Seen>()

    /** Records the message and returns true, or returns false for a duplicate. */
    @Synchronized
    fun tryAcquire(key: String, contentHash: String, body: String? = null): Boolean {
        val now = clock()
        val normalized = body?.let(::normalize)
        val iterator = seen.entries.iterator()
        var duplicate = false
        while (iterator.hasNext()) {
            val (entry, record) = iterator.next()
            val age = now - record.at
            if (age >= sameKeyWindowMillis || age < 0) {
                iterator.remove()
                continue
            }
            if (entry.contentHash == contentHash) {
                val window = if (entry.key == key) sameKeyWindowMillis else crossSourceWindowMillis
                if (age < window) duplicate = true
            } else if (entry.key != key && age < crossSourceWindowMillis &&
                isTruncatedCopy(normalized, record.normalizedBody)
            ) {
                duplicate = true
            }
        }
        if (duplicate) return false
        seen[Entry(key, contentHash)] = Seen(now, normalized)
        while (seen.size > maxEntries) {
            val eldest = seen.keys.iterator()
            eldest.next()
            eldest.remove()
        }
        return true
    }

    companion object {
        const val SAME_KEY_WINDOW_MILLIS = 10 * 60 * 1000L
        const val CROSS_SOURCE_WINDOW_MILLIS = 30 * 1000L
        const val MAX_ENTRIES = 256
        const val MIN_TRUNCATED_CHARS = 12
        private const val MAX_STORED_CHARS = 500
        private val IGNORED = Regex("[\\s\\u2026]|\\.\\.\\.")

        internal fun normalize(body: String): String = body.replace(IGNORED, "").take(MAX_STORED_CHARS)

        internal fun isTruncatedCopy(a: String?, b: String?): Boolean {
            if (a == null || b == null || a == b) return false
            val (shorter, longer) = if (a.length <= b.length) a to b else b to a
            return shorter.length >= MIN_TRUNCATED_CHARS && longer.startsWith(shorter)
        }
    }
}
