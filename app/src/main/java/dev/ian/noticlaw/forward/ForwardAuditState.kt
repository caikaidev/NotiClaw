package dev.ian.noticlaw.forward

enum class ForwardStatus {
    PENDING,
    RETRYING,
    SUCCESS,
    PARTIAL,
    FAILED,
    SKIPPED
}

/**
 * Per-target forward results kept in one audit column as
 * `TARGET|STATUS|reason;TARGET|STATUS|reason`, plus an aggregate status.
 */
object ForwardAuditState {
    private const val ENTRY_SEPARATOR = ";"
    private const val FIELD_SEPARATOR = "|"
    private const val MAX_REASON_CHARS = 80

    data class Entry(
        val target: ForwardTargetType,
        val status: ForwardStatus,
        val reason: String?
    )

    fun initial(targets: Collection<ForwardTargetType>): String =
        encode(targets.map { Entry(it, ForwardStatus.PENDING, null) })

    fun update(
        detail: String?,
        target: ForwardTargetType,
        status: ForwardStatus,
        reason: String?
    ): String {
        val entries = decode(detail).filterNot { it.target == target } +
            Entry(target, status, reason)
        return encode(entries.sortedBy { it.target.ordinal })
    }

    fun decode(detail: String?): List<Entry> = detail.orEmpty()
        .split(ENTRY_SEPARATOR)
        .mapNotNull { raw ->
            val fields = raw.split(FIELD_SEPARATOR, limit = 3)
            if (fields.size < 2) return@mapNotNull null
            Entry(
                target = runCatching { ForwardTargetType.valueOf(fields[0]) }.getOrNull()
                    ?: return@mapNotNull null,
                status = runCatching { ForwardStatus.valueOf(fields[1]) }.getOrNull()
                    ?: return@mapNotNull null,
                reason = fields.getOrNull(2)?.takeIf(String::isNotBlank)
            )
        }

    /** PENDING while any target is in flight, otherwise SUCCESS / PARTIAL / FAILED. */
    fun aggregate(detail: String?): ForwardStatus? {
        val statuses = decode(detail).map { it.status }
        if (statuses.isEmpty()) return null
        return when {
            statuses.any { it == ForwardStatus.PENDING || it == ForwardStatus.RETRYING } ->
                ForwardStatus.PENDING
            statuses.all { it == ForwardStatus.SUCCESS } -> ForwardStatus.SUCCESS
            statuses.any { it == ForwardStatus.SUCCESS } -> ForwardStatus.PARTIAL
            statuses.all { it == ForwardStatus.SKIPPED } -> ForwardStatus.SKIPPED
            else -> ForwardStatus.FAILED
        }
    }

    private fun encode(entries: List<Entry>): String = entries.joinToString(ENTRY_SEPARATOR) {
        listOfNotNull(it.target.name, it.status.name, it.reason?.let(::sanitize))
            .joinToString(FIELD_SEPARATOR)
    }

    private fun sanitize(reason: String): String = reason
        .replace(ENTRY_SEPARATOR, " ")
        .replace(FIELD_SEPARATOR, " ")
        .take(MAX_REASON_CHARS)
}
