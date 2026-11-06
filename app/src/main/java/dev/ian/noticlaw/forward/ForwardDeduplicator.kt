package dev.ian.noticlaw.forward

/**
 * Suppresses repeated forwards of one message.
 *
 * - Same notification key and same content: the app re-posted or merged the
 *   notification, so a long window applies.
 * - Different key, same content: the notification and SMS-broadcast paths saw the
 *   same message, which arrive within moments of each other, so a short window
 *   applies and a genuinely repeated message later still goes through.
 */
class ForwardDeduplicator(
    private val clock: () -> Long = System::currentTimeMillis,
    private val sameKeyWindowMillis: Long = SAME_KEY_WINDOW_MILLIS,
    private val crossSourceWindowMillis: Long = CROSS_SOURCE_WINDOW_MILLIS,
    private val maxEntries: Int = MAX_ENTRIES
) {
    private data class Entry(val key: String, val contentHash: String)

    private val seen = LinkedHashMap<Entry, Long>()

    /** Records the message and returns true, or returns false for a duplicate. */
    @Synchronized
    fun tryAcquire(key: String, contentHash: String): Boolean {
        val now = clock()
        val iterator = seen.entries.iterator()
        var duplicate = false
        while (iterator.hasNext()) {
            val (entry, at) = iterator.next()
            val age = now - at
            if (age >= sameKeyWindowMillis || age < 0) {
                iterator.remove()
                continue
            }
            if (entry.contentHash != contentHash) continue
            val window = if (entry.key == key) sameKeyWindowMillis else crossSourceWindowMillis
            if (age < window) duplicate = true
        }
        if (duplicate) return false
        seen[Entry(key, contentHash)] = now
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
    }
}
