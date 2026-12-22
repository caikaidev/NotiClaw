package dev.ian.noticlaw.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashRecoveryPolicyTest {

    @Test
    fun firstCrashSchedulesQuickRecoveryAndBackoffGrows() {
        val now = 10_000_000L
        val (first, history1) = CrashRecoveryPolicy.decideAfterCrash(emptyList(), now)
        assertTrue(first.shouldScheduleImmediate)
        assertEquals(15_000L, first.delayMillis)

        val (second, history2) = CrashRecoveryPolicy.decideAfterCrash(history1, now + 60_000L)
        assertEquals(60_000L, second.delayMillis)
        val (third, history3) = CrashRecoveryPolicy.decideAfterCrash(history2, now + 120_000L)
        assertEquals(180_000L, third.delayMillis)

        val (fourth, _) = CrashRecoveryPolicy.decideAfterCrash(history3, now + 180_000L)
        assertFalse("A crash storm must not restart in a tight loop", fourth.shouldScheduleImmediate)
        assertTrue(fourth.throttled)
    }

    @Test
    fun crashesOutsideTheWindowAreForgotten() {
        val old = listOf(1_000L, 2_000L, 3_000L)
        val now = 3_000L + CrashRecoveryPolicy.CRASH_WINDOW_MILLIS + 1L
        val (decision, history) = CrashRecoveryPolicy.decideAfterCrash(old, now)
        assertTrue(decision.shouldScheduleImmediate)
        assertEquals(listOf(now), history)
    }

    @Test
    fun listenerRepairEscalatesOnlyWhenNeeded() {
        val now = 1_000_000L
        assertEquals(
            ListenerRepairAction.NONE,
            CrashRecoveryPolicy.decideListenerRepair(true, ListenerHealthState(connected = true), now)
        )
        assertEquals(
            ListenerRepairAction.NONE,
            CrashRecoveryPolicy.decideListenerRepair(false, ListenerHealthState(connected = false), now)
        )
        assertEquals(
            ListenerRepairAction.REQUEST_REBIND,
            CrashRecoveryPolicy.decideListenerRepair(true, ListenerHealthState(connected = false), now)
        )
        assertEquals(
            ListenerRepairAction.NONE,
            CrashRecoveryPolicy.decideListenerRepair(
                true,
                ListenerHealthState(connected = false, rebindRequests = 1, lastRebindRequestedAt = now - 1_000L),
                now
            )
        )
        assertEquals(
            ListenerRepairAction.FORCE_REBIND,
            CrashRecoveryPolicy.decideListenerRepair(
                true,
                ListenerHealthState(connected = false, rebindRequests = 1, lastRebindRequestedAt = now - 60_000L),
                now
            )
        )
    }
}
