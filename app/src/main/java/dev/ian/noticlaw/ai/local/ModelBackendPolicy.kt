package dev.ian.noticlaw.ai.local

enum class ModelBackendPreference {
    AUTO,
    CPU
}

internal object ModelBackendPolicy {
    fun candidates(
        cachedBackend: ModelExecutionBackend?,
        preference: ModelBackendPreference = ModelBackendPreference.AUTO
    ): List<ModelExecutionBackend> {
        if (preference == ModelBackendPreference.CPU) {
            return listOf(ModelExecutionBackend.CPU)
        }
        return when (cachedBackend) {
            ModelExecutionBackend.CPU -> listOf(ModelExecutionBackend.CPU)
            ModelExecutionBackend.GPU,
            null -> listOf(
                ModelExecutionBackend.GPU,
                ModelExecutionBackend.CPU
            )
        }
    }
}
