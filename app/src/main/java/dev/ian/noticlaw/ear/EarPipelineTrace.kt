package dev.ian.noticlaw.ear

import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Ordered stages a notification passes through on its way to the headphones. */
enum class EarStage {
    ARRIVAL,
    TRIGGER,
    FILTER,
    QUOTA,
    QUEUE,
    TRANSLATE,
    PRE_SPEAK,
    PLAYBACK
}

enum class EarStageOutcome {
    PASS,
    SKIP,
    FALLBACK,
    FAIL
}

/**
 * One structured `event=ear_stage` log line per stage transition plus process-wide counters,
 * so a support bundle shows exactly where real notifications stop. Never logs message text.
 */
object EarPipelineTrace {
    private val counters = ConcurrentHashMap<String, AtomicInteger>()

    fun record(
        stage: EarStage,
        outcome: EarStageOutcome,
        key: String?,
        reason: String? = null,
        detail: String? = null
    ) {
        val normalizedReason = reason?.lowercase()
        counters.getOrPut(counterKey(stage, outcome, normalizedReason)) { AtomicInteger() }
            .incrementAndGet()
        val format = "event=ear_stage stage=%s outcome=%s reason=%s key=%s detail=%s"
        val args = arrayOf<Any?>(
            stage.name.lowercase(),
            outcome.name.lowercase(),
            normalizedReason ?: "none",
            key ?: "none",
            detail ?: "none"
        )
        if (outcome == EarStageOutcome.FAIL) {
            Timber.w(format, *args)
        } else {
            Timber.i(format, *args)
        }
    }

    /** Counter snapshot keyed `stage.outcome[.reason]`, sorted for stable output. */
    fun snapshot(): Map<String, Int> =
        counters.entries.associate { it.key to it.value.get() }.toSortedMap()

    internal fun reset() {
        counters.clear()
    }

    internal fun counterKey(stage: EarStage, outcome: EarStageOutcome, reason: String?): String =
        buildString {
            append(stage.name.lowercase())
            append('.')
            append(outcome.name.lowercase())
            if (reason != null) {
                append('.')
                append(reason.lowercase())
            }
        }
}
