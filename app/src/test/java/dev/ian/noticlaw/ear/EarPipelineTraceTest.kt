package dev.ian.noticlaw.ear

import org.junit.Assert.assertEquals
import org.junit.Test

class EarPipelineTraceTest {

    @Test
    fun countsEveryStageOutcomeAndReason() {
        EarPipelineTrace.reset()
        EarPipelineTrace.record(EarStage.ARRIVAL, EarStageOutcome.SKIP, "k1", "unmonitored_package")
        EarPipelineTrace.record(EarStage.ARRIVAL, EarStageOutcome.SKIP, "k2", "UNMONITORED_PACKAGE")
        EarPipelineTrace.record(EarStage.FILTER, EarStageOutcome.SKIP, "k3", "GROUP_CHAT")
        EarPipelineTrace.record(EarStage.TRANSLATE, EarStageOutcome.FALLBACK, "k4", "LOCAL_INFERENCE_FAILED")
        EarPipelineTrace.record(EarStage.PLAYBACK, EarStageOutcome.PASS, "k4", "spoken")
        EarPipelineTrace.record(EarStage.QUEUE, EarStageOutcome.PASS, "k5")

        assertEquals(
            mapOf(
                "arrival.skip.unmonitored_package" to 2,
                "filter.skip.group_chat" to 1,
                "playback.pass.spoken" to 1,
                "queue.pass" to 1,
                "translate.fallback.local_inference_failed" to 1
            ),
            EarPipelineTrace.snapshot()
        )
        EarPipelineTrace.reset()
    }
}
