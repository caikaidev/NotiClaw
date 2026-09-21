package dev.ian.noticlaw.ai.local

internal object ModelBackendPolicy {
    fun candidates(
        cachedBackend: ModelExecutionBackend?
    ): List<ModelExecutionBackend> = when (cachedBackend) {
        ModelExecutionBackend.CPU -> listOf(ModelExecutionBackend.CPU)
        ModelExecutionBackend.GPU,
        null -> listOf(
            ModelExecutionBackend.GPU,
            ModelExecutionBackend.CPU
        )
    }
}
