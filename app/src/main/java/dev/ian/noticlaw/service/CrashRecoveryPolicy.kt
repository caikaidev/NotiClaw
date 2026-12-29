package dev.ian.noticlaw.service

enum class ListenerRepairAction {
    NONE,
    REQUEST_REBIND,
    FORCE_REBIND
}

data class CrashRecoveryDecision(
    val shouldScheduleImmediate: Boolean,
    val delayMillis: Long,
    val recentCrashCount: Int,
    val throttled: Boolean
)

/**
 * Pure policy deciding crash-recovery backoff and listener repair escalation so a
 * process recovers automatically after a crash without entering a tight restart loop.
 */
object CrashRecoveryPolicy {
    const val CRASH_WINDOW_MILLIS = 10 * 60_000L
    const val MAX_IMMEDIATE_RECOVERIES_IN_WINDOW = 3
    private val BACKOFF_DELAYS_MILLIS = longArrayOf(15_000L, 60_000L, 180_000L)

    fun pruneCrashWindow(
        timestamps: List<Long>,
        now: Long,
        windowMillis: Long = CRASH_WINDOW_MILLIS
    ): List<Long> = timestamps
        .filter { ts -> ts <= now && now - ts in 0..windowMillis }
        .sorted()

    /**
     * Evaluates whether to schedule an immediate post-crash alarm after recording a new
     * crash at [now]. [priorCrashTimestamps] contains previously persisted crash timestamps.
     */
    fun decideAfterCrash(
        priorCrashTimestamps: List<Long>,
        now: Long
    ): Pair<CrashRecoveryDecision, List<Long>> {
        val updated = pruneCrashWindow(priorCrashTimestamps, now) + now
        val count = updated.size
        if (count > MAX_IMMEDIATE_RECOVERIES_IN_WINDOW) {
            return CrashRecoveryDecision(
                shouldScheduleImmediate = false,
                delayMillis = 0L,
                recentCrashCount = count,
                throttled = true
            ) to updated
        }
        val delay = BACKOFF_DELAYS_MILLIS[(count - 1).coerceIn(0, BACKOFF_DELAYS_MILLIS.lastIndex)]
        return CrashRecoveryDecision(
            shouldScheduleImmediate = true,
            delayMillis = delay,
            recentCrashCount = count,
            throttled = false
        ) to updated
    }

    /**
     * Chooses the least invasive listener repair action needed when the watchdog or
     * post-crash receiver runs.
     */
    fun decideListenerRepair(
        permissionGranted: Boolean,
        state: ListenerHealthState,
        now: Long
    ): ListenerRepairAction {
        if (!permissionGranted || state.connected) {
            return ListenerRepairAction.NONE
        }
        if (ListenerHealthPolicy.isRebindPending(state, now)) {
            return ListenerRepairAction.NONE
        }
        return if (state.rebindRequests > 0) {
            ListenerRepairAction.FORCE_REBIND
        } else {
            ListenerRepairAction.REQUEST_REBIND
        }
    }
}
