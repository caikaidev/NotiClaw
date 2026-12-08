package dev.ian.noticlaw.ai.local

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

enum class ModelExecutionBackend {
    GPU,
    CPU
}

enum class ModelBackendPhase {
    IDLE,
    INITIALIZING,
    READY,
    FAILED
}

data class ModelBackendStatus(
    val phase: ModelBackendPhase = ModelBackendPhase.IDLE,
    val activeBackend: ModelExecutionBackend? = null,
    val fallbackReason: String? = null
)

class AndroidLiteRtEngine(
    private val context: Context,
    private val modelManager: ModelManager
) : LiteRtEngine {
    private val initializationMutex = Mutex()
    private val generationMutex = Mutex()
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _backendStatus = MutableStateFlow(ModelBackendStatus())
    private val reinitRequested = AtomicBoolean(false)
    private var engine: Engine? = null
    private var initializedModelPath: String? = null
    private var initializedBackend: ModelExecutionBackend? = null

    private val _backendPreference = MutableStateFlow(
        preferences.getString(KEY_PREFERENCE, null)
            ?.let { runCatching { ModelBackendPreference.valueOf(it) }.getOrNull() }
            ?: ModelBackendPreference.AUTO
    )

    val backendStatus: StateFlow<ModelBackendStatus> = _backendStatus.asStateFlow()
    val backendPreference: StateFlow<ModelBackendPreference> = _backendPreference.asStateFlow()

    suspend fun setBackendPreference(preference: ModelBackendPreference) {
        generationMutex.withLock {
            if (_backendPreference.value == preference) {
                return
            }
            preferences.edit { putString(KEY_PREFERENCE, preference.name) }
            _backendPreference.value = preference
            closeInitializedEngine()
            _backendStatus.value = ModelBackendStatus()
            Timber.i("event=model_backend_preference_changed preference=%s", preference)
        }
    }

    override val isReady: Boolean
        get() = modelManager.activeModel() != null

    override val activeBackendName: String?
        get() = _backendStatus.value.activeBackend?.name

    override val backendFallbackReason: String?
        get() = _backendStatus.value.fallbackReason

    override suspend fun generate(prompt: String): String =
        runGeneration(
            prompt = prompt,
            conversationConfig = CONVERSATION_CONFIG,
            responseFormat = ANALYSIS_RESPONSE_FORMAT,
            unconstrainedFallbackConfig = UNCONSTRAINED_ANALYSIS_CONFIG
        )

    override suspend fun generateFreeform(prompt: String, maxOutputTokens: Int): String =
        runGeneration(
            prompt = prompt,
            conversationConfig = ConversationConfig(
                samplerConfig = SamplerConfig(
                    topK = 20,
                    topP = 0.9,
                    temperature = 0.2,
                    seed = 0
                ),
                maxOutputToken = maxOutputTokens,
                thinkingConfig = ThinkingConfig(
                    enableThinking = false,
                    thinkingTokenBudget = 0
                ),
                enableResponseFormat = false
            ),
            responseFormat = null
        )

    private suspend fun runGeneration(
        prompt: String,
        conversationConfig: ConversationConfig,
        responseFormat: ResponseFormat?,
        unconstrainedFallbackConfig: ConversationConfig? = null
    ): String = withContext(Dispatchers.Default) {
        generationMutex.withLock {
            val model = modelManager.activeModel()
                ?: error("No compatible local model has been imported.")
            var gpuFailure: Exception? = null
            val candidates = backendCandidates(model)

            candidates.forEach { backend ->
                _backendStatus.value = ModelBackendStatus(
                    phase = ModelBackendPhase.INITIALIZING,
                    activeBackend = backend,
                    fallbackReason = gpuFailure?.diagnosticMessage()
                )
                try {
                    val localEngine = initializedEngine(model, backend)
                    val response = sendMessageWithConstraintFallback(
                        localEngine = localEngine,
                        model = model,
                        backend = backend,
                        prompt = prompt,
                        conversationConfig = conversationConfig,
                        responseFormat = responseFormat,
                        unconstrainedFallbackConfig = unconstrainedFallbackConfig
                    )
                    cacheSuccessfulBackend(model, backend)
                    _backendStatus.value = ModelBackendStatus(
                        phase = ModelBackendPhase.READY,
                        activeBackend = backend,
                        fallbackReason = gpuFailure?.diagnosticMessage()
                    )
                    Timber.i(
                        "event=model_generation_completed backend=%s responseChars=%d fallback=%s",
                        backend,
                        response.length,
                        gpuFailure?.diagnosticMessage() ?: "none"
                    )
                    return@withLock response
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    closeInitializedEngine()
                    if (backend == ModelExecutionBackend.GPU && candidates.last() != backend) {
                        gpuFailure = failure
                        Timber.w(
                            failure,
                            "event=model_backend_failed backend=%s fallback=CPU",
                            backend
                        )
                    } else {
                        gpuFailure?.let(failure::addSuppressed)
                        _backendStatus.value = ModelBackendStatus(
                            phase = ModelBackendPhase.FAILED,
                            activeBackend = backend,
                            fallbackReason = gpuFailure?.diagnosticMessage()
                        )
                        throw failure
                    }
                }
            }
            error("No local model backend was available.")
        }
    }

    private fun sendMessageWithConstraintFallback(
        localEngine: Engine,
        model: LocalModelInfo,
        backend: ModelExecutionBackend,
        prompt: String,
        conversationConfig: ConversationConfig,
        responseFormat: ResponseFormat?,
        unconstrainedFallbackConfig: ConversationConfig?
    ): String {
        if (responseFormat == null) {
            return localEngine.createConversation(conversationConfig).use { conversation ->
                conversation.sendMessage(prompt).toString()
            }
        }
        if (unconstrainedFallbackConfig != null && isConstrainedDecodingDisabled(model)) {
            return localEngine.createConversation(unconstrainedFallbackConfig).use { conversation ->
                conversation.sendMessage(prompt).toString()
            }
        }
        return try {
            val constrainedResponse = localEngine.createConversation(conversationConfig).use { conversation ->
                conversation.sendMessage(
                    prompt,
                    responseFormat = responseFormat
                ).toString()
            }
            if (
                unconstrainedFallbackConfig != null &&
                !ConstrainedDecodingPolicy.isUsableConstrainedAnalysisOutput(constrainedResponse)
            ) {
                disableConstrainedDecodingForModel(model)
                Timber.w(
                    "event=model_constrained_decoding_unusable_output model=%s backend=%s responseChars=%d",
                    model.file.name,
                    backend,
                    constrainedResponse.length
                )
                localEngine.createConversation(unconstrainedFallbackConfig).use { conversation ->
                    conversation.sendMessage(prompt).toString()
                }
            } else {
                constrainedResponse
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            if (
                unconstrainedFallbackConfig == null ||
                !ConstrainedDecodingPolicy.isConstrainedDecodingFailure(failure)
            ) {
                throw failure
            }
            disableConstrainedDecodingForModel(model)
            Timber.w(
                failure,
                "event=model_constrained_decoding_fallback model=%s backend=%s",
                model.file.name,
                backend
            )
            localEngine.createConversation(unconstrainedFallbackConfig).use { conversation ->
                conversation.sendMessage(prompt).toString()
            }
        }
    }

    /**
     * Flags the engine for re-initialization. A timed-out native inference may still
     * be holding the GPU, so the engine is only closed and rebuilt lazily inside
     * [initializedEngine], which is serialized behind [generationMutex] and therefore
     * runs after the stuck call has finished.
     */
    override fun markInferenceTimedOut() {
        if (reinitRequested.compareAndSet(false, true)) {
            Timber.w("event=model_engine_reset_scheduled reason=inference_timeout")
        }
    }

    override suspend fun release() {
        generationMutex.withLock {
            if (engine == null) {
                return
            }
            closeInitializedEngine()
            _backendStatus.value = ModelBackendStatus()
            Timber.i("event=model_engine_released")
        }
    }

    suspend fun resetBackendSelection() {
        generationMutex.withLock {
            preferences.edit {
                remove(KEY_MODEL_FILE)
                remove(KEY_BUILD_FINGERPRINT)
                remove(KEY_BACKEND)
                remove(KEY_CONSTRAINED_DISABLED_MODEL)
            }
            closeInitializedEngine()
            _backendStatus.value = ModelBackendStatus()
            Timber.i("event=model_backend_selection_reset")
        }
    }

    private suspend fun initializedEngine(
        model: LocalModelInfo,
        backend: ModelExecutionBackend
    ): Engine = initializationMutex.withLock {
        val resetRequired = reinitRequested.compareAndSet(true, false)
        engine?.takeIf {
            !resetRequired &&
                initializedModelPath == model.file.absolutePath &&
                initializedBackend == backend
        }?.let { return it }
        if (resetRequired && engine != null) {
            Timber.i("event=model_engine_reset reason=inference_timeout")
        }
        engine?.close()
        Timber.i(
            "event=model_backend_initializing backend=%s model=%s soc=%s",
            backend,
            model.file.name,
            socModel()
        )
        Engine(
            EngineConfig(
                modelPath = model.file.absolutePath,
                backend = backend.toLiteRtBackend(),
                cacheDir = context.cacheDir.absolutePath
            )
        ).also {
            it.initialize()
            engine = it
            initializedModelPath = model.file.absolutePath
            initializedBackend = backend
        }
    }

    private suspend fun closeInitializedEngine() {
        initializationMutex.withLock {
            engine?.close()
            engine = null
            initializedModelPath = null
            initializedBackend = null
        }
    }

    private fun backendCandidates(model: LocalModelInfo): List<ModelExecutionBackend> =
        ModelBackendPolicy.candidates(cachedBackend(model), _backendPreference.value)

    private fun cachedBackend(model: LocalModelInfo): ModelExecutionBackend? {
        if (
            preferences.getString(KEY_MODEL_FILE, null) != model.file.name ||
            preferences.getString(KEY_BUILD_FINGERPRINT, null) != Build.FINGERPRINT
        ) {
            return null
        }
        return preferences.getString(KEY_BACKEND, null)?.let {
            runCatching { ModelExecutionBackend.valueOf(it) }.getOrNull()
        }
    }

    private fun cacheSuccessfulBackend(
        model: LocalModelInfo,
        backend: ModelExecutionBackend
    ) {
        preferences.edit {
            putString(KEY_MODEL_FILE, model.file.name)
            putString(KEY_BUILD_FINGERPRINT, Build.FINGERPRINT)
            putString(KEY_BACKEND, backend.name)
        }
    }

    private fun isConstrainedDecodingDisabled(model: LocalModelInfo): Boolean =
        preferences.getString(KEY_CONSTRAINED_DISABLED_MODEL, null) == model.file.name

    private fun disableConstrainedDecodingForModel(model: LocalModelInfo) {
        preferences.edit {
            putString(KEY_CONSTRAINED_DISABLED_MODEL, model.file.name)
        }
    }

    private fun socModel(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL
        } else {
            Build.HARDWARE
        }

    private fun ModelExecutionBackend.toLiteRtBackend(): Backend = when (this) {
        ModelExecutionBackend.GPU -> Backend.GPU()
        ModelExecutionBackend.CPU -> Backend.CPU()
    }

    private fun Exception.diagnosticMessage(): String =
        "${javaClass.simpleName}: ${message ?: "no message"}"

    private companion object {
        const val PREFERENCES_NAME = "model_backend"
        const val KEY_MODEL_FILE = "model_file"
        const val KEY_BUILD_FINGERPRINT = "build_fingerprint"
        const val KEY_BACKEND = "backend"
        const val KEY_PREFERENCE = "backend_preference"
        const val KEY_CONSTRAINED_DISABLED_MODEL = "constrained_disabled_model"
        val ANALYSIS_SAMPLER_CONFIG = SamplerConfig(
            topK = 1,
            topP = 1.0,
            temperature = 0.0,
            seed = 0
        )
        val ANALYSIS_THINKING_CONFIG = ThinkingConfig(
            enableThinking = false,
            thinkingTokenBudget = 0
        )
        val CONVERSATION_CONFIG = ConversationConfig(
            samplerConfig = ANALYSIS_SAMPLER_CONFIG,
            maxOutputToken = 128,
            thinkingConfig = ANALYSIS_THINKING_CONFIG,
            enableResponseFormat = true
        )
        val UNCONSTRAINED_ANALYSIS_CONFIG = ConversationConfig(
            samplerConfig = ANALYSIS_SAMPLER_CONFIG,
            maxOutputToken = 256,
            thinkingConfig = ANALYSIS_THINKING_CONFIG,
            enableResponseFormat = false
        )
        val ANALYSIS_RESPONSE_FORMAT = ResponseFormat.regex(
            ConstrainedDecodingPolicy.ANALYSIS_RESPONSE_REGEX
        )
    }
}
