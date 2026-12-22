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
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseCallback
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SessionConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.ConcurrentLinkedQueue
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
    private val abandonedNativeTurns = ConcurrentLinkedQueue<AbandonedNativeTurn>()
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
            if (!reclaimAbandonedNativeTurns(NATIVE_RECLAIM_WAIT_MILLIS)) {
                Timber.w("event=model_warm_up_skipped reason=native_turn_still_running")
                return@withLock false
            }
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
                thinkingConfig = null,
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
            check(reclaimAbandonedNativeTurns(NATIVE_RECLAIM_WAIT_MILLIS)) {
                "A previous native inference is still running; skipping this request."
            }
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
                    if (ConstrainedDecodingPolicy.isTemplatePrefixMismatchFailure(failure)) {
                        // Template prefix errors are model/template issues, never GPU backend errors.
                        // Keep the loaded engine warm instead of tearing down and reloading 2.57GB on CPU.
                        _backendStatus.value = ModelBackendStatus(
                            phase = ModelBackendPhase.READY,
                            activeBackend = backend,
                            fallbackReason = gpuFailure?.diagnosticMessage()
                        )
                        Timber.w(
                            failure,
                            "event=model_template_prefix_error_kept_engine backend=%s",
                            backend
                        )
                        throw failure
                    }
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
            val turn = executeUnconstrainedWithTemplateFallback(
                localEngine = acquired.engine,
                model = model,
                backend = backend,
                config = conversationConfig,
                prompt = prompt,
                includeDiagnostics = includeDiagnostics
            )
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
                val fallbackTurn = executeUnconstrainedWithTemplateFallback(
                    localEngine = freshEngine,
                    model = model,
                    backend = backend,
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
            if (ConstrainedDecodingPolicy.isTemplatePrefixMismatchFailure(failure)) {
                val fallbackConfig = unconstrainedFallbackConfig ?: conversationConfig
                Timber.w(
                    failure,
                    "event=model_template_prefix_mismatch_fallback model=%s backend=%s stage=constrained_to_fallback",
                    model.file.name,
                    backend
                )
                val fallbackTurn = executeUnconstrainedWithTemplateFallback(
                    localEngine = acquired.engine,
                    model = model,
                    backend = backend,
                    config = fallbackConfig,
                    prompt = prompt,
                    includeDiagnostics = includeDiagnostics
                )
                val note = if (includeDiagnostics) {
                    "template_mismatch(${ConstrainedDecodingPolicy.compactPreview(failure.diagnosticMessage(), 100)})"
                } else {
                    null
                }
                return HealthCheckGenerationResult(
                    output = fallbackTurn.output,
                    diagnostics = if (includeDiagnostics) {
                        fallbackTurn.toDiagnostics("template_mismatch->fallback", note)
                    } else {
                        null
                    }
                )
            }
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
            val fallbackTurn = executeUnconstrainedWithTemplateFallback(
                localEngine = freshEngine,
                model = model,
                backend = backend,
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
        val turn = executeUnconstrainedWithTemplateFallback(
            localEngine = acquired.engine,
            model = model,
            backend = backend,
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
            val retriedTurn = executeUnconstrainedWithTemplateFallback(
                localEngine = freshEngine,
                model = model,
                backend = backend,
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
            isSessionFallbackRequired(model) -> "session_fallback"
            isFreshEngineRequired(model) -> "unconstrained_fresh"
            acquired.reused -> "unconstrained_cached_reused"
            else -> "unconstrained_cached"
        }
        return HealthCheckGenerationResult(
            output = turn.output,
            diagnostics = if (includeDiagnostics) turn.toDiagnostics(mode, null) else null
        )
    }

    /**
     * Runs an unconstrained turn and transparently recovers from LiteRT-LM's
     * `rendered string does not start with previous` Jinja template prefix error
     * on the SAME warm engine:
     * 1. Retries with clean ConversationConfig (no `extraContext` / `thinkingConfig`).
     * 2. Falls back to raw `Engine.createSession(...)` (bypasses Conversation template
     *    history prefix checks completely) and remembers this model needs Session mode.
     */
    private suspend fun executeUnconstrainedWithTemplateFallback(
        localEngine: Engine,
        model: LocalModelInfo,
        backend: ModelExecutionBackend,
        config: ConversationConfig,
        prompt: String,
        includeDiagnostics: Boolean
    ): ConversationTurnResult {
        if (isSessionFallbackRequired(model)) {
            return executeSessionTurn(
                localEngine = localEngine,
                samplerConfig = config.samplerConfig,
                prompt = prompt,
                maxOutputTokens = config.maxOutputToken
            )
        }
        return try {
            executeUnconstrainedTurn(
                localEngine = localEngine,
                config = config,
                prompt = prompt,
                sendExtraContext = emptyMap(),
                includeDiagnostics = includeDiagnostics
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            if (!ConstrainedDecodingPolicy.isTemplatePrefixMismatchFailure(failure)) {
                throw failure
            }
            Timber.w(
                failure,
                "event=model_template_prefix_mismatch_fallback model=%s backend=%s stage=retry_clean_conversation",
                model.file.name,
                backend
            )
            val cleanConfig = ConversationConfig(
                samplerConfig = config.samplerConfig,
                automaticToolCalling = false,
                extraContext = emptyMap(),
                maxOutputToken = config.maxOutputToken,
                thinkingConfig = null,
                enableResponseFormat = false
            )
            try {
                executeUnconstrainedTurn(
                    localEngine = localEngine,
                    config = cleanConfig,
                    prompt = prompt,
                    sendExtraContext = emptyMap(),
                    includeDiagnostics = includeDiagnostics
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (retryFailure: Exception) {
                if (!ConstrainedDecodingPolicy.isTemplatePrefixMismatchFailure(retryFailure)) {
                    throw retryFailure
                }
                markSessionFallbackRequired(model)
                Timber.w(
                    retryFailure,
                    "event=model_template_prefix_mismatch_fallback model=%s backend=%s stage=session_fallback",
                    model.file.name,
                    backend
                )
                executeSessionTurn(
                    localEngine = localEngine,
                    samplerConfig = config.samplerConfig,
                    prompt = prompt,
                    maxOutputTokens = config.maxOutputToken
                )
            }
        }
    }

    private fun executeConstrainedTurn(
        localEngine: Engine,
        config: ConversationConfig,
        prompt: String,
        responseFormat: ResponseFormat,
        includeDiagnostics: Boolean
    ): ConversationTurnResult = localEngine.createConversation(config).use { conversation ->
        try {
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
        } catch (cancellation: CancellationException) {
            runCatching { conversation.cancelProcess() }
            throw cancellation
        }
    }

    private suspend fun executeUnconstrainedTurn(
        localEngine: Engine,
        config: ConversationConfig,
        prompt: String,
        sendExtraContext: Map<String, Any> = emptyMap(),
        includeDiagnostics: Boolean
    ): ConversationTurnResult {
        val conversation = localEngine.createConversation(config)
        var closeNow = true
        try {
            val templateTail = if (includeDiagnostics) renderTemplateTail(conversation, prompt) else null
            val tokensBefore = runCatching { conversation.getTokenCount() }.getOrNull()
            val lock = Any()
            val contentBuilder = StringBuilder()
            val channelBuilders = LinkedHashMap<String, StringBuilder>()
            var chunkCount = 0
            NativeStreamAwaiter.await(
                start = { onFinished ->
                    // Callbacks run on a native-attached thread; an exception escaping them aborts the process.
                    val callback = object : MessageCallback {
                        override fun onMessage(message: Message) {
                            runCatching {
                                val text = message.toString()
                                val channels = message.channels
                                synchronized(lock) {
                                    chunkCount++
                                    if (text.isNotEmpty()) contentBuilder.append(text)
                                    channels.forEach { (key, value) ->
                                        if (value.isNotEmpty()) {
                                            channelBuilders.getOrPut(key) { StringBuilder() }.append(value)
                                        }
                                    }
                                }
                            }
                        }

                        override fun onDone() = onFinished(null)

                        override fun onError(throwable: Throwable) = onFinished(throwable)
                    }
                    if (sendExtraContext.isEmpty()) {
                        conversation.sendMessageAsync(prompt, callback)
                    } else {
                        conversation.sendMessageAsync(prompt, callback, extraContext = sendExtraContext)
                    }
                },
                cancelNative = { conversation.cancelProcess() },
                onNativeStillRunning = { stillRunning ->
                    closeNow = false
                    abandonNativeTurn(stillRunning, conversation, "conversation")
                }
            )
            val tokensAfter = runCatching { conversation.getTokenCount() }.getOrNull()
            return synchronized(lock) {
                ConversationTurnResult(
                    output = contentBuilder.toString(),
                    channels = channelBuilders.mapValues { it.value.toString() },
                    chunkCount = chunkCount,
                    tokensBefore = tokensBefore,
                    tokensAfter = tokensAfter,
                    templateTail = templateTail
                )
            }
        } finally {
            if (closeNow) runCatching { conversation.close() }
        }
    }

    private suspend fun executeSessionTurn(
        localEngine: Engine,
        samplerConfig: SamplerConfig?,
        prompt: String,
        maxOutputTokens: Int?
    ): ConversationTurnResult {
        val session = localEngine.createSession(SessionConfig(samplerConfig = samplerConfig))
        var closeNow = true
        try {
            val maxChars = ((maxOutputTokens ?: 256) * 8).coerceIn(256, 4096)
            val lock = Any()
            val outputBuilder = StringBuilder()
            var chunkCount = 0
            val capped = AtomicBoolean(false)
            NativeStreamAwaiter.await(
                start = { onFinished ->
                    session.generateContentStream(
                        listOf(InputData.Text(prompt)),
                        object : ResponseCallback {
                            override fun onNext(response: String) {
                                if (capped.get()) return
                                val reachedCap = synchronized(lock) {
                                    chunkCount++
                                    outputBuilder.append(response)
                                    outputBuilder.length >= maxChars
                                }
                                if (reachedCap && capped.compareAndSet(false, true)) {
                                    runCatching { session.cancelProcess() }
                                }
                            }

                            override fun onDone() = onFinished(null)

                            override fun onError(throwable: Throwable) =
                                onFinished(if (capped.get()) null else throwable)
                        }
                    )
                },
                cancelNative = { session.cancelProcess() },
                onNativeStillRunning = { stillRunning ->
                    closeNow = false
                    abandonNativeTurn(stillRunning, session, "session")
                }
            )
            return synchronized(lock) {
                ConversationTurnResult(
                    output = outputBuilder.toString(),
                    channels = emptyMap(),
                    chunkCount = chunkCount,
                    tokensBefore = null,
                    tokensAfter = null,
                    templateTail = null
                )
            }
        } finally {
            if (closeNow) runCatching { session.close() }
        }
    }

    /**
     * Keeps a native handle whose generation ignored cancellation alive until the native
     * worker reports completion, then frees it from [reclaimAbandonedNativeTurns]. Freeing
     * it earlier is a use-after-free in native code.
     */
    private fun abandonNativeTurn(stillRunning: Job, handle: AutoCloseable, kind: String) {
        abandonedNativeTurns.add(AbandonedNativeTurn(stillRunning, handle))
        reinitRequested.set(true)
        Timber.e(
            "event=model_native_turn_still_running kind=%s action=defer_close pending=%d",
            kind,
            abandonedNativeTurns.size
        )
    }

    /**
     * Frees handles of abandoned native turns that have finished. Returns false when any
     * native generation is still running, in which case the engine must not be reused or closed.
     */
    private suspend fun reclaimAbandonedNativeTurns(waitMillis: Long): Boolean {
        if (abandonedNativeTurns.isEmpty()) return true
        var allClear = true
        val iterator = abandonedNativeTurns.iterator()
        while (iterator.hasNext()) {
            val turn = iterator.next()
            val done = withTimeoutOrNull(waitMillis) {
                turn.finished.join()
                true
            } ?: false
            if (done) {
                runCatching { turn.handle.close() }
                iterator.remove()
                Timber.i("event=model_native_turn_reclaimed")
            } else {
                allClear = false
            }
        }
        return allClear
    }

    private class AbandonedNativeTurn(val finished: Job, val handle: AutoCloseable)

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
                    remove(KEY_SESSION_FALLBACK_MODEL)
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
        check(engine == null || reclaimAbandonedNativeTurns(NATIVE_RECLAIM_WAIT_MILLIS)) {
            "Cannot rebuild the engine while a native inference is still running."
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
            if (engine != null && !reclaimAbandonedNativeTurns(NATIVE_RECLAIM_WAIT_MILLIS)) {
                Timber.e("event=model_engine_close_deferred reason=native_turn_still_running")
                reinitRequested.set(true)
                return
            }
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

    private fun isSessionFallbackRequired(model: LocalModelInfo): Boolean =
        preferences.getString(KEY_SESSION_FALLBACK_MODEL, null) == model.file.name

    private fun markSessionFallbackRequired(model: LocalModelInfo) {
        preferences.edit {
            putString(KEY_SESSION_FALLBACK_MODEL, model.file.name)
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
        const val KEY_SESSION_FALLBACK_MODEL = "session_fallback_model"
        const val NATIVE_RECLAIM_WAIT_MILLIS = 5_000L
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
