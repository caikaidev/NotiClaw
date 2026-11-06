package dev.ian.noticlaw.forward

import org.junit.Assert.assertEquals
import org.junit.Test

class ForwardAuditStateTest {
    private val targets = listOf(ForwardTargetType.BARK, ForwardTargetType.TELEGRAM)

    @Test
    fun initialIsPending() {
        assertEquals(ForwardStatus.PENDING, ForwardAuditState.aggregate(ForwardAuditState.initial(targets)))
    }

    @Test
    fun allSuccess() {
        var d = ForwardAuditState.initial(targets)
        targets.forEach { d = ForwardAuditState.update(d, it, ForwardStatus.SUCCESS, null) }
        assertEquals(ForwardStatus.SUCCESS, ForwardAuditState.aggregate(d))
    }

    @Test
    fun mixedIsPartialAndReasonSurvivesRoundTrip() {
        var d = ForwardAuditState.initial(targets)
        d = ForwardAuditState.update(d, ForwardTargetType.BARK, ForwardStatus.SUCCESS, null)
        d = ForwardAuditState.update(d, ForwardTargetType.TELEGRAM, ForwardStatus.FAILED, "HTTP 400;|x")
        assertEquals(ForwardStatus.PARTIAL, ForwardAuditState.aggregate(d))
        assertEquals("HTTP 400  x", ForwardAuditState.decode(d).last().reason)
    }

    @Test
    fun retryingKeepsAggregatePending() {
        var d = ForwardAuditState.initial(listOf(ForwardTargetType.BARK))
        d = ForwardAuditState.update(d, ForwardTargetType.BARK, ForwardStatus.RETRYING, "IOException")
        assertEquals(ForwardStatus.PENDING, ForwardAuditState.aggregate(d))
    }

    @Test
    fun allFailed() {
        val d = ForwardAuditState.update(null, ForwardTargetType.BARK, ForwardStatus.FAILED, "x")
        assertEquals(ForwardStatus.FAILED, ForwardAuditState.aggregate(d))
    }
}
