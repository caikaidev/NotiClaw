package dev.ian.noticlaw.ai.local

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.core.content.edit
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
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
        get() = modelManager.hasActiveModel()

    override val isLoaded: Boolean
        get() = engine != null &&
            !reinitRequested.get() &&
            _backendStatus.value.phase == ModelBackendPhase.READY

    override suspend fun warmUp(): Boolean = withContext(Dispatchers.Default) {
        generationMutex.withLock {
            val model = modelManager.activeModel() ?: return@withLock false
            if (isLoaded && initializedModelPath == model.file.absolutePath) {
                return@withLock true
            }
            val candidates = backendCandidates(model)
            var gpuFailure: Exception? = null
            for (backend in candidates) {
                _backendStatus.value = ModelBackendStatus(
                    phase = ModelBackendPhase.INITIALIZING,
                    activeBackend = backend,
                    fallbackReason = gpuFailure?.diagnosticMessage()
                )
                val startedAt = SystemClock.elapsedRealtime()
                try {
                    initializedEngine(model, backend)
                    _backendStatus.value = ModelBackendStatus(
                        phase = ModelBackendPhase.READY,
                        activeBackend = backend,
                        fallbackReason = gpuFailure?.diagnosticMessage()
                    )
                    Timber.i(
                        "event=model_warm_up_completed backend=%s durationMs=%d",
                        backend,
                        SystemClock.elapsedRealtime() - startedAt
                    )
                    return@withLock true
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (failure: Exception) {
                    closeInitializedEngine()
                    if (backend == ModelExecutionBackend.GPU && candidates.last() != backend) {
                        gpuFailure = failure
                        Timber.w(failure, "event=model_warm_up_backend_failed backend=%s fallback=CPU", backend)
                    } else {
                        _backendStatus.value = ModelBackendStatus(
                            phase = ModelBackendPhase.FAILED,
                            activeBackend = backend,
                            fallbackReason = gpuFailure?.diagnosticMessage()
                        )
                        Timber.w(failure, "event=model_warm_up_failed backend=%s", backend)
                        return@withLock false
                    }
                }
            }
            false
        }
    }

    override val activeBackendName: String?
        get() = _backendStatus.value.activeBackend?.name

    override val backendFallbackReason: String?
        get() = _backendStatus.value.fallbackReason

    override suspend fun generate(prompt: String): String =
        runGeneration(
            prompt = prompt,
            conversationConfig = CONVERSATION_CONFIG,
            responseFormat = ANALYSIS_RESPONSE_FORMAT,
            unconstrainedFallbackConfig = UNCONSTRAINED_ANALYSIS_CONFIG,
            includeDiagnostics = false
        ).output

    override suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
        runGeneration(
            prompt = prompt,
            conversationConfig = CONVERSATION_CONFIG,
            responseFormat = ANALYSIS_RESPONSE_FORMAT,
            unconstrainedFallbackConfig = UNCONSTRAINED_ANALYSIS_CONFIG,
            includeDiagnostics = true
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
                automaticToolCalling = false,
                extraContext = DISABLE_THINKING_CONTEXT,
                maxOutputToken = maxOutputTokens,
                thinkingConfig = ANALYSIS_THINKING_CONFIG,
                enableResponseFormat = false
            ),
            responseFormat = null,
            includeDiagnostics = false
        ).output

    private suspend fun runGeneration(
        prompt: String,
        conversationConfig: ConversationConfig,
        responseFormat: ResponseFormat?,
        unconstrainedFallbackConfig: ConversationConfig? = null,
        includeDiagnostics: Boolean = false
    ): HealthCheckGenerationResult = withContext(Dispatchers.Default) {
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
                    val acquired = initializedEngine(model, backend)
                    val result = sendMessageWithConstraintFallback(
                        acquired = acquired,
                        model = model,
                        backend = backend,
                        prompt = prompt,
                        conversationConfig = conversationConfig,
                        responseFormat = responseFormat,
                        unconstrainedFallbackConfig = unconstrainedFallbackConfig,
                        includeDiagnostics = includeDiagnostics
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
                        result.output.length,
                        gpuFailure?.diagnosticMessage() ?: "none"
                    )
                    return@withLock result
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

    private suspend fun sendMessageWithConstraintFallback(
        acquired: AcquiredEngine,
        model: LocalModelInfo,
        backend: ModelExecutionBackend,
        prompt: String,
        conversationConfig: ConversationConfig,
        responseFormat: ResponseFormat?,
        unconstrainedFallbackConfig: ConversationConfig?,
        includeDiagnostics: Boolean
    ): HealthCheckGenerationResult {
        if (responseFormat == null) {
            val turn = executeUnconstrainedTurn(acquired.engine, conversationConfig, prompt, includeDiagnostics)
            return HealthCheckGenerationResult(
                output = turn.output,
                diagnostics = if (includeDiagnostics) turn.toDiagnostics("freeform", null) else null
            )
        }
        if (unconstrainedFallbackConfig != null && isConstrainedDecodingDisabled(model)) {
            return executeUnconstrainedWithFreshRetry(
                acquired = acquired,
                model = model,
                backend = backend,
                prompt = prompt,
                config = unconstrainedFallbackConfig,
                includeDiagnostics = includeDiagnostics
            )
        }
        return try {
            val constrainedTurn = executeConstrainedTurn(
                localEngine = acquired.engine,
                config = conversationConfig,
                prompt = prompt,
                responseFormat = responseFormat,
                includeDiagnostics = includeDiagnostics
            )
            if (
                unconstrainedFallbackConfig != null &&
                !ConstrainedDecodingPolicy.isUsableConstrainedAnalysisOutput(constrainedTurn.output)
            ) {
                disableConstrainedDecodingForModel(model)
                Timber.w(
                    "event=model_constrained_decoding_unusable_output model=%s backend=%s responseChars=%d",
                    model.file.name,
                    backend,
                    constrainedTurn.output.length
                )
                closeInitializedEngine()
                val freshEngine = initializedEngine(model, backend).engine
                val fallbackTurn = executeUnconstrainedTurn(
                    localEngine = freshEngine,
                    config = unconstrainedFallbackConfig,
                    prompt = prompt,
                    includeDiagnostics = includeDiagnostics
                )
                val constrainedSummary = if (includeDiagnostics) {
                    "unusable(len=${constrainedTurn.output.length},preview=\"${ConstrainedDecodingPolicy.compactPreview(constrainedTurn.output, 80)}\")"
                } else {
                    null
                }
                HealthCheckGenerationResult(
                    output = fallbackTurn.output,
                    diagnostics = if (includeDiagnostics) {
                        fallbackTurn.toDiagnostics("constrained->unconstrained_fresh", constrainedSummary)
                    } else {
                        null
                    }
                )
            } else {
                HealthCheckGenerationResult(
                    output = constrainedTurn.output,
                    diagnostics = if (includeDiagnostics) {
                        constrainedTurn.toDiagnostics("constrained", null)
                    } else {
                        null
                    }
                )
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
            closeInitializedEngine()
            val freshEngine = initializedEngine(model, backend).engine
            val fallbackTurn = executeUnconstrainedTurn(
                localEngine = freshEngine,
                config = unconstrainedFallbackConfig,
                prompt = prompt,
                includeDiagnostics = includeDiagnostics
            )
            val constrainedSummary = if (includeDiagnostics) {
                "error(${ConstrainedDecodingPolicy.compactPreview(failure.diagnosticMessage(), 100)})"
            } else {
                null
            }
            HealthCheckGenerationResult(
                output = fallbackTurn.output,
                diagnostics = if (includeDiagnostics) {
                    fallbackTurn.toDiagnostics("constrained_err->unconstrained_fresh", constrainedSummary)
                } else {
                    null
                }
            )
        }
    }

    private suspend fun executeUnconstrainedWithFreshRetry(
        acquired: AcquiredEngine,
        model: LocalModelInfo,
        backend: ModelExecutionBackend,
        prompt: String,
        config: ConversationConfig,
        includeDiagnostics: Boolean
    ): HealthCheckGenerationResult {
        val turn = executeUnconstrainedTurn(
            localEngine = acquired.engine,
            config = config,
            prompt = prompt,
            includeDiagnostics = includeDiagnostics
        )
        if (
            acquired.reused &&
            !ConstrainedDecodingPolicy.isUsableConstrainedAnalysisOutput(turn.output)
        ) {
            markFreshEngineRequired(model)
            Timber.w(
                "event=model_reused_engine_unusable_output_retry model=%s backend=%s responseChars=%d",
                model.file.name,
                backend,
                turn.output.length
            )
            closeInitializedEngine()
            val freshEngine = initializedEngine(model, backend).engine
            val retriedTurn = executeUnconstrainedTurn(
                localEngine = freshEngine,
                config = config,
                prompt = prompt,
                includeDiagnostics = includeDiagnostics
            )
            val reusedSummary = if (includeDiagnostics) {
                "reused_unusable(len=${turn.output.length},preview=\"${ConstrainedDecodingPolicy.compactPreview(turn.output, 80)}\")"
            } else {
                null
            }
            return HealthCheckGenerationResult(
                output = retriedTurn.output,
                diagnostics = if (includeDiagnostics) {
                    retriedTurn.toDiagnostics("unconstrained_reused->fresh", reusedSummary)
                } else {
                    null
                }
            )
        }
        val mode = when {
            isFreshEngineRequired(model) -> "unconstrained_fresh"
            acquired.reused -> "unconstrained_cached_reused"
            else -> "unconstrained_cached"
        }
        return HealthCheckGenerationResult(
            output = turn.output,
            diagnostics = if (includeDiagnostics) turn.toDiagnostics(mode, null) else null
        )
    }

    private fun executeConstrainedTurn(
        localEngine: Engine,
        config: ConversationConfig,
        prompt: String,
        responseFormat: ResponseFormat,
        includeDiagnostics: Boolean
    ): ConversationTurnResult = localEngine.createConversation(config).use { conversation ->
        val templateTail = if (includeDiagnostics) renderTemplateTail(conversation, prompt) else null
        val tokensBefore = runCatching { conversation.getTokenCount() }.getOrNull()
        val message = conversation.sendMessage(
            prompt,
            extraContext = DISABLE_THINKING_CONTEXT,
            responseFormat = responseFormat
        )
        val tokensAfter = runCatching { conversation.getTokenCount() }.getOrNull()
        ConversationTurnResult(
            output = message.toString(),
            channels = message.channels,
            chunkCount = 1,
            tokensBefore = tokensBefore,
            tokensAfter = tokensAfter,
            templateTail = templateTail
        )
    }

    private suspend fun executeUnconstrainedTurn(
        localEngine: Engine,
        config: ConversationConfig,
        prompt: String,
        includeDiagnostics: Boolean
    ): ConversationTurnResult = localEngine.createConversation(config).use { conversation ->
        val templateTail = if (includeDiagnostics) renderTemplateTail(conversation, prompt) else null
        val tokensBefore = runCatching { conversation.getTokenCount() }.getOrNull()
        val contentBuilder = StringBuilder()
        val channelBuilders = LinkedHashMap<String, StringBuilder>()
        var chunkCount = 0
        conversation.sendMessageAsync(
            prompt,
            extraContext = DISABLE_THINKING_CONTEXT
        ).collect { chunk ->
            chunkCount++
            val text = chunk.toString()
            if (text.isNotEmpty()) {
                contentBuilder.append(text)
            }
            chunk.channels.forEach { (key, value) ->
                if (value.isNotEmpty()) {
                    channelBuilders.getOrPut(key) { StringBuilder() }.append(value)
                }
            }
        }
        val tokensAfter = runCatching { conversation.getTokenCount() }.getOrNull()
        ConversationTurnResult(
            output = contentBuilder.toString(),
            channels = channelBuilders.mapValues { it.value.toString() },
            chunkCount = chunkCount,
            tokensBefore = tokensBefore,
            tokensAfter = tokensAfter,
            templateTail = templateTail
        )
    }

    @OptIn(ExperimentalApi::class)
    private fun renderTemplateTail(conversation: Conversation, prompt: String): String? =
        runCatching {
            val rendered = conversation.renderMessageIntoString(
                Message.user(prompt),
                DISABLE_THINKING_CONTEXT
            )
            ConstrainedDecodingPolicy.compactPreview(rendered.takeLast(90), 90)
        }.getOrNull()

    private fun ConversationTurnResult.toDiagnostics(
        mode: String,
        constrainedNote: String?
    ): String = ConstrainedDecodingPolicy.formatDiagnostics(
        mode = mode,
        channels = channels,
        chunkCount = chunkCount,
        tokensBefore = tokensBefore,
        tokensAfter = tokensAfter,
        templateTail = templateTail,
        constrainedNote = constrainedNote
    )

    private data class ConversationTurnResult(
        val output: String,
        val channels: Map<String, String>,
        val chunkCount: Int,
        val tokensBefore: Int?,
        val tokensAfter: Int?,
        val templateTail: String?
    )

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

    suspend fun resetBackendSelection(clearCompatibilityFlags: Boolean = false) {
        generationMutex.withLock {
            preferences.edit {
                remove(KEY_MODEL_FILE)
                remove(KEY_BUILD_FINGERPRINT)
                remove(KEY_BACKEND)
                if (clearCompatibilityFlags) {
                    remove(KEY_CONSTRAINED_DISABLED_MODEL)
                    remove(KEY_FRESH_ENGINE_REQUIRED_MODEL)
                }
            }
            closeInitializedEngine()
            _backendStatus.value = ModelBackendStatus()
            Timber.i("event=model_backend_selection_reset")
        }
    }

    private suspend fun initializedEngine(
        model: LocalModelInfo,
        backend: ModelExecutionBackend
    ): AcquiredEngine = initializationMutex.withLock {
        val resetRequired = reinitRequested.compareAndSet(true, false) ||
            isFreshEngineRequired(model)
        engine?.takeIf {
            !resetRequired &&
                initializedModelPath == model.file.absolutePath &&
                initializedBackend == backend
        }?.let { return AcquiredEngine(engine = it, reused = true) }
        if (resetRequired && engine != null) {
            Timber.i("event=model_engine_reset reason=reinit_required")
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
        }.let { AcquiredEngine(engine = it, reused = false) }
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

    private fun isFreshEngineRequired(model: LocalModelInfo): Boolean =
        preferences.getString(KEY_FRESH_ENGINE_REQUIRED_MODEL, null) == model.file.name

    private fun markFreshEngineRequired(model: LocalModelInfo) {
        preferences.edit {
            putString(KEY_FRESH_ENGINE_REQUIRED_MODEL, model.file.name)
        }
    }

    private data class AcquiredEngine(
        val engine: Engine,
        val reused: Boolean
    )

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
        const val KEY_FRESH_ENGINE_REQUIRED_MODEL = "fresh_engine_required_model"
        val DISABLE_THINKING_CONTEXT: Map<String, Any> = mapOf("enable_thinking" to false)
        val ANALYSIS_SAMPLER_CONFIG = SamplerConfig(
            topK = 1,
            topP = 1.0,
            temperature = 0.0,
            seed = 0
        )
        val ANALYSIS_THINKING_CONFIG = ThinkingConfig(
            enableThinking = false
        )
        val CONVERSATION_CONFIG = ConversationConfig(
            samplerConfig = ANALYSIS_SAMPLER_CONFIG,
            automaticToolCalling = false,
            extraContext = DISABLE_THINKING_CONTEXT,
            maxOutputToken = 128,
            thinkingConfig = ANALYSIS_THINKING_CONFIG,
            enableResponseFormat = true
        )
        val UNCONSTRAINED_ANALYSIS_CONFIG = ConversationConfig(
            samplerConfig = ANALYSIS_SAMPLER_CONFIG,
            automaticToolCalling = false,
            extraContext = DISABLE_THINKING_CONTEXT,
            maxOutputToken = 256,
            thinkingConfig = null,
            enableResponseFormat = false
        )
        val ANALYSIS_RESPONSE_FORMAT = ResponseFormat.regex(
            ConstrainedDecodingPolicy.ANALYSIS_RESPONSE_REGEX
        )
    }
}
