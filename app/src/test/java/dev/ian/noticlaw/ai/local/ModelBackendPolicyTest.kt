package dev.ian.noticlaw.ai.local

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelBackendPolicyTest {
    @Test
    fun newModelTriesGpuThenCpu() {
        assertEquals(
            listOf(ModelExecutionBackend.GPU, ModelExecutionBackend.CPU),
            ModelBackendPolicy.candidates(cachedBackend = null)
        )
    }

    @Test
    fun successfulGpuRetainsCpuFallback() {
        assertEquals(
            listOf(ModelExecutionBackend.GPU, ModelExecutionBackend.CPU),
            ModelBackendPolicy.candidates(ModelExecutionBackend.GPU)
        )
    }

    @Test
    fun cpuPreferenceNeverTriesGpu() {
        assertEquals(
            listOf(ModelExecutionBackend.CPU),
            ModelBackendPolicy.candidates(ModelExecutionBackend.GPU, ModelBackendPreference.CPU)
        )
    }

    @Test
    fun cachedCpuSkipsKnownFailingGpu() {
        assertEquals(
            listOf(ModelExecutionBackend.CPU),
            ModelBackendPolicy.candidates(ModelExecutionBackend.CPU)
        )
    }
}
