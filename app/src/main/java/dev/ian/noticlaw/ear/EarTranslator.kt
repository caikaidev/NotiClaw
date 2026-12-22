package dev.ian.noticlaw.ear

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarPromptBuilder
import dev.ian.noticlaw.domain.ear.EarTemplateFormatter
import dev.ian.noticlaw.domain.ear.EarTranslationParser
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import timber.log.Timber

enum class TranslationSource {
    L0_CHARGE_TEMPLATE,
    L0_ENGLISH_PASSTHROUGH,
    L0_COMMON_PHRASE,
    L0_MEMORY_CACHE,
    L0_CORPUS_CACHE,
    L0_TRUNCATED_FALLBACK,
    L0_HIDDEN_CONTENT_NOTICE,
    L1_LOCAL_MODEL,
    L1_LOCAL_TRUNCATED_COMPLETION,
    L2_REMOTE_MODEL,
    L2_REMOTE_TRUNCATED_COMPLETION
}

enum class TranslationUnavailableReason {
    EMPTY_INPUT,
    LOCAL_MODEL_NOT_READY,
    LOCAL_MODEL_COLD,
    LOCAL_QUEUE_TIMEOUT,
    LOCAL_INFERENCE_TIMEOUT,
    LOCAL_INFERENCE_FAILED,
    OUTPUT_REJECTED_NON_ENGLISH,
    OUTPUT_UNPARSEABLE,
    REMOTE_DISABLED_OR_FAILED
}

data class EarTranslationResult(
    val englishText: String,
    val source: TranslationSource,
    val isDeterministicAlert: Boolean = false,
    val hasBuiltInLeadIn: Boolean = false
)

sealed interface EarTranslationOutcome {
    data class Translated(val result: EarTranslationResult) : EarTranslationOutcome
    data class Unavailable(val reason: TranslationUnavailableReason) : EarTranslationOutcome
}

/**
 * Shared cache adapter backed by `corpus_entries` so already-translated corpus sentences
 * serve as an L0 cache and newly heard ear briefings flow back into the local corpus.
 */
interface EarCorpusCache {
    suspend fun findEnglishByFingerprint(fingerprint: String): String?
    suspend fun recordBriefingTranslation(
        chineseText: String,
        englishText: String,
        sourcePackage: String,
        sourceAppName: String?,
        timestamp: Long
    )
}

/**
 * Tiered translator and truncated-notification processor for ear briefings:
 * - L0: Charge templates (never LLM), English passthrough (non-truncated), common phrases,
 *   validated memory LRU, validated corpus DB cache, and deterministic truncated fallback.
 * - L1: Warm local LiteRT-LM model serialized via [InferenceScheduler] with strict latency budget;
 *   skips immediately when cold and triggers async warm-up.
 * - L2: Optional user-enabled remote AI (only when explicitly allowed in Ear settings and egress policy).
 *
 * Strict English invariant: every returned [EarTranslationResult.englishText] passes
 * [EarLanguageGuard.isSafeEnglishSpeech] (zero CJK characters).
 */
class EarTranslator(
    private val localEngine: LiteRtEngine,
    private val inferenceScheduler: InferenceScheduler,
    private val remoteConfig: StateFlow<RemoteAiConfig>,
    private val remoteTransport: ChatCompletionTransport,
    private val corpusCache: EarCorpusCache,
    private val onLocalModelCold: () -> Unit = {},
    private val egressPolicyProvider: () -> DataEgressPolicy = {
        DataEgressPolicy(remoteNetworkAllowed = RoutingAnalyzer.isRemoteActive(remoteConfig.value))
    },
    private val localQueueTimeoutMillis: Long = DEFAULT_LOCAL_QUEUE_TIMEOUT_MILLIS,
    private val localInferenceTimeoutMillis: Long = DEFAULT_LOCAL_INFERENCE_TIMEOUT_MILLIS,
    private val remoteTimeoutMillis: Long = DEFAULT_REMOTE_TIMEOUT_MILLIS
) {
    private val memoryCache = object : LinkedHashMap<String, String>(MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MEMORY_CACHE_CAPACITY
    }

    suspend fun translate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarTranslationResult? = when (val outcome = translateWithOutcome(candidate, config)) {
        is EarTranslationOutcome.Translated -> outcome.result
        is EarTranslationOutcome.Unavailable -> null
    }

    suspend fun translateWithOutcome(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarTranslationOutcome {
        // L0-1: Deterministic charge template — never send monetary amounts through an LLM.
        candidate.chargeAlert?.let { alert ->
            val formatted = EarTemplateFormatter.formatChargeAlert(alert, config.maskChargeAmounts)
            if (EarLanguageGuard.isSafeEnglishSpeech(formatted)) {
                return EarTranslationOutcome.Translated(
                    EarTranslationResult(
                        englishText = formatted,
                        source = TranslationSource.L0_CHARGE_TEMPLATE,
                        isDeterministicAlert = true,
                        hasBuiltInLeadIn = true
                    )
                )
            }
        }

        if (candidate.contentHidden) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = EarTemplateFormatter.formatHiddenContentNotice(
                        packageName = candidate.packageName,
                        appLabel = candidate.appName,
                        sender = candidate.sender,
                        isHighPriority = candidate.priority == Priority.HIGH
                    ),
                    source = TranslationSource.L0_HIDDEN_CONTENT_NOTICE,
                    hasBuiltInLeadIn = true
                )
            )
        }

        val sanitized = candidate.sanitizedText.trim()
        if (sanitized.isEmpty()) {
            return EarTranslationOutcome.Unavailable(TranslationUnavailableReason.EMPTY_INPUT)
        }

        // Truncated notifications require AI understanding & completion (or deterministic
        // incomplete-message degradation) rather than raw passthrough or corpus caching.
        if (candidate.truncation.isTruncated) {
            return handleTruncatedCandidate(candidate, config)
        }

        // L0-2: Already clean English (strictly zero CJK).
        if (EarTemplateFormatter.isPrimarilyEnglish(sanitized) && EarLanguageGuard.isSafeEnglishSpeech(sanitized)) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = EarTemplateFormatter.clampWords(sanitized),
                    source = TranslationSource.L0_ENGLISH_PASSTHROUGH
                )
            )
        }

        // L0-3: Common short phrase lookup.
        EarTemplateFormatter.lookupCommonPhrase(sanitized)
            ?.takeIf(EarLanguageGuard::isSafeEnglishSpeech)
            ?.let { phrase ->
                return EarTranslationOutcome.Translated(
                    EarTranslationResult(
                        englishText = phrase,
                        source = TranslationSource.L0_COMMON_PHRASE
                    )
                )
            }

        val fingerprint = ChineseCorpusProcessor.buildFingerprint(sanitized)
        if (fingerprint.isNotEmpty()) {
            // L0-4: Validated in-memory LRU cache.
            getFromMemoryCache(fingerprint)?.let { cached ->
                if (EarLanguageGuard.isSafeEnglishSpeech(cached)) {
                    return EarTranslationOutcome.Translated(
                        EarTranslationResult(
                            englishText = cached,
                            source = TranslationSource.L0_MEMORY_CACHE
                        )
                    )
                } else {
                    removeFromMemoryCache(fingerprint)
                    Timber.w("event=ear_cache_rejected_non_english source=memory")
                }
            }
            // L0-5: Validated shared corpus_entries translation cache.
            val corpusEnglish = runCatching { corpusCache.findEnglishByFingerprint(fingerprint) }
                .onFailure { Timber.w(it, "event=ear_corpus_cache_lookup_failed") }
                .getOrNull()
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            if (corpusEnglish != null) {
                val clamped = EarTemplateFormatter.clampWords(corpusEnglish)
                if (EarLanguageGuard.isSafeEnglishSpeech(clamped)) {
                    putInMemoryCache(fingerprint, clamped)
                    return EarTranslationOutcome.Translated(
                        EarTranslationResult(
                            englishText = clamped,
                            source = TranslationSource.L0_CORPUS_CACHE
                        )
                    )
                } else {
                    Timber.w("event=ear_cache_rejected_non_english source=corpus")
                }
            }
        }

        // L1: Local on-device LiteRT-LM model (only when warm/loaded; cold triggers async warm-up and skips).
        val localPrompt = EarPromptBuilder.buildTranslationPrompt(sanitized)
        val localAttempt = tryLocalModel(prompt = localPrompt, rejectTrailingEllipsis = false)
        if (localAttempt is ModelAttempt.Success) {
            recordTranslatedPair(fingerprint, candidate, localAttempt.text)
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = localAttempt.text,
                    source = TranslationSource.L1_LOCAL_MODEL
                )
            )
        }

        // L2: Optional Remote AI (explicit opt-in in Ear settings + Remote AI active + DataEgressPolicy).
        val remoteAttempt = tryRemoteModel(
            prompt = localPrompt,
            config = config,
            rejectTrailingEllipsis = false
        )
        if (remoteAttempt is ModelAttempt.Success) {
            recordTranslatedPair(fingerprint, candidate, remoteAttempt.text)
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = remoteAttempt.text,
                    source = TranslationSource.L2_REMOTE_MODEL
                )
            )
        }

        val failureReason = resolveUnavailableReason(
            localFailure = localAttempt as ModelAttempt.Failed,
            remoteFailure = remoteAttempt as ModelAttempt.Failed
        )
        Timber.i(
            "event=ear_translation_unavailable key=%s reason=%s",
            candidate.notificationKey,
            failureReason
        )
        return EarTranslationOutcome.Unavailable(failureReason)
    }

    private suspend fun handleTruncatedCandidate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarTranslationOutcome {
        val fragment = candidate.truncation.cleanedFragment.ifBlank { candidate.sanitizedText }
        val sourceLabel = EarTemplateFormatter.buildSourcePhrase(
            packageName = candidate.packageName,
            appLabel = candidate.appName,
            sender = candidate.sender
        )
        val localPrompt = EarPromptBuilder.buildTruncatedUnderstandingPrompt(
            sourceLabel = sourceLabel,
            sanitizedTitle = candidate.sanitizedTitle,
            sanitizedContext = candidate.sanitizedContext,
            sanitizedFragment = fragment,
            reasons = candidate.truncation.reasons
        )

        val localAttempt = tryLocalModel(prompt = localPrompt, rejectTrailingEllipsis = true)
        if (localAttempt is ModelAttempt.Success) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = localAttempt.text,
                    source = TranslationSource.L1_LOCAL_TRUNCATED_COMPLETION,
                    hasBuiltInLeadIn = hasSelfContainedLeadIn(localAttempt.text, candidate)
                )
            )
        }

        // For optional remote fallback, never send the real sender name over the network.
        val remoteSourceLabel = EarTemplateFormatter.spokenAppLabel(candidate.packageName, candidate.appName)
        val remoteTitle = candidate.sanitizedTitle?.takeUnless { title ->
            candidate.sender != null && title.equals(candidate.sender, ignoreCase = true)
        }
        val remotePrompt = EarPromptBuilder.buildTruncatedUnderstandingPrompt(
            sourceLabel = remoteSourceLabel,
            sanitizedTitle = remoteTitle,
            sanitizedContext = candidate.sanitizedContext,
            sanitizedFragment = fragment,
            reasons = candidate.truncation.reasons
        )
        val remoteAttempt = tryRemoteModel(
            prompt = remotePrompt,
            config = config,
            rejectTrailingEllipsis = true
        )
        if (remoteAttempt is ModelAttempt.Success) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = remoteAttempt.text,
                    source = TranslationSource.L2_REMOTE_TRUNCATED_COMPLETION,
                    hasBuiltInLeadIn = hasSelfContainedLeadIn(remoteAttempt.text, candidate)
                )
            )
        }

        // Cold model, timeout, or AI failure: degrade immediately within latency budget
        // using the deterministic English-only incomplete-message template + safe key points.
        val reason = resolveUnavailableReason(
            localFailure = localAttempt as ModelAttempt.Failed,
            remoteFailure = remoteAttempt as ModelAttempt.Failed
        )
        val fallback = EarTemplateFormatter.formatTruncatedFallback(candidate)
        Timber.i(
            "event=ear_truncated_fallback key=%s reason=%s signals=%s",
            candidate.notificationKey,
            reason,
            candidate.truncation.reasons.joinToString(",")
        )
        return EarTranslationOutcome.Translated(
            EarTranslationResult(
                englishText = fallback,
                source = TranslationSource.L0_TRUNCATED_FALLBACK,
                hasBuiltInLeadIn = true
            )
        )
    }

    private sealed interface ModelAttempt {
        data class Success(val text: String) : ModelAttempt
        data class Failed(val reason: TranslationUnavailableReason) : ModelAttempt
    }

    private suspend fun tryLocalModel(
        prompt: String,
        rejectTrailingEllipsis: Boolean
    ): ModelAttempt {
        if (!localEngine.isReady) {
            return ModelAttempt.Failed(TranslationUnavailableReason.LOCAL_MODEL_NOT_READY)
        }
        if (!localEngine.isLoaded) {
            Timber.i("event=ear_local_model_cold_skip")
            onLocalModelCold()
            return ModelAttempt.Failed(TranslationUnavailableReason.LOCAL_MODEL_COLD)
        }
        val result = inferenceScheduler.run(
            queueTimeout = localQueueTimeoutMillis,
            inferenceTimeout = localInferenceTimeoutMillis
        ) {
            localEngine.generateFreeform(
                prompt = prompt,
                maxOutputTokens = MAX_LOCAL_OUTPUT_TOKENS
            )
        }
        return result.fold(
            onSuccess = { raw ->
                val parsed = EarTranslationParser.parse(
                    rawOutput = raw,
                    rejectTrailingEllipsis = rejectTrailingEllipsis
                )
                if (parsed != null && EarLanguageGuard.isSafeEnglishSpeech(parsed)) {
                    ModelAttempt.Success(parsed)
                } else {
                    val reason = if (EarLanguageGuard.containsCjk(raw)) {
                        Timber.w("event=ear_local_translation_rejected_non_english chars=%d", raw.length)
                        TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH
                    } else {
                        Timber.w("event=ear_local_translation_unparseable chars=%d", raw.length)
                        TranslationUnavailableReason.OUTPUT_UNPARSEABLE
                    }
                    ModelAttempt.Failed(reason)
                }
            },
            onFailure = { failure ->
                when (failure) {
                    is TimeoutCancellationException -> {
                        Timber.w("event=ear_local_translation_timeout budgetMs=%d", localInferenceTimeoutMillis)
                        ModelAttempt.Failed(TranslationUnavailableReason.LOCAL_INFERENCE_TIMEOUT)
                    }
                    is CancellationException -> throw failure
                    is InferenceScheduler.QueueTimeoutException -> {
                        Timber.w("event=ear_local_queue_timeout budgetMs=%d", localQueueTimeoutMillis)
                        ModelAttempt.Failed(TranslationUnavailableReason.LOCAL_QUEUE_TIMEOUT)
                    }
                    else -> {
                        Timber.w(failure, "event=ear_local_translation_failed")
                        ModelAttempt.Failed(TranslationUnavailableReason.LOCAL_INFERENCE_FAILED)
                    }
                }
            }
        )
    }

    private suspend fun tryRemoteModel(
        prompt: String,
        config: EarBriefingConfig,
        rejectTrailingEllipsis: Boolean
    ): ModelAttempt {
        if (!config.allowRemoteTranslation) {
            return ModelAttempt.Failed(TranslationUnavailableReason.REMOTE_DISABLED_OR_FAILED)
        }
        val remote = remoteConfig.value
        if (!RoutingAnalyzer.isRemoteActive(remote)) {
            return ModelAttempt.Failed(TranslationUnavailableReason.REMOTE_DISABLED_OR_FAILED)
        }
        val allowed = egressPolicyProvider().isAllowed(
            DataEgressRequest(
                target = DataEgressTarget.NETWORK,
                containsNotificationContent = true,
                userInitiated = false
            )
        )
        if (!allowed) {
            return ModelAttempt.Failed(TranslationUnavailableReason.REMOTE_DISABLED_OR_FAILED)
        }

        return try {
            val raw = withTimeout(remoteTimeoutMillis) {
                remoteTransport.complete(
                    ChatCompletionRequest(
                        endpoint = remote.chatCompletionsUrl,
                        apiKey = remote.apiKey,
                        model = remote.model,
                        prompt = prompt,
                        maxOutputTokens = MAX_REMOTE_OUTPUT_TOKENS
                    )
                )
            }
            val parsed = EarTranslationParser.parse(
                rawOutput = raw,
                rejectTrailingEllipsis = rejectTrailingEllipsis
            )
            if (parsed != null && EarLanguageGuard.isSafeEnglishSpeech(parsed)) {
                ModelAttempt.Success(parsed)
            } else {
                val reason = if (EarLanguageGuard.containsCjk(raw)) {
                    Timber.w("event=ear_remote_translation_rejected_non_english chars=%d", raw.length)
                    TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH
                } else {
                    Timber.w("event=ear_remote_translation_unparseable chars=%d", raw.length)
                    TranslationUnavailableReason.OUTPUT_UNPARSEABLE
                }
                ModelAttempt.Failed(reason)
            }
        } catch (timeout: TimeoutCancellationException) {
            Timber.w("event=ear_remote_translation_timeout budgetMs=%d", remoteTimeoutMillis)
            ModelAttempt.Failed(TranslationUnavailableReason.REMOTE_DISABLED_OR_FAILED)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Timber.w(failure, "event=ear_remote_translation_failed")
            ModelAttempt.Failed(TranslationUnavailableReason.REMOTE_DISABLED_OR_FAILED)
        }
    }

    private fun resolveUnavailableReason(
        localFailure: ModelAttempt.Failed,
        remoteFailure: ModelAttempt.Failed
    ): TranslationUnavailableReason {
        if (remoteFailure.reason == TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH) {
            return TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH
        }
        return localFailure.reason
    }

    private fun hasSelfContainedLeadIn(text: String, candidate: EarBriefingCandidate): Boolean {
        val lower = text.lowercase()
        if (lower.startsWith("incomplete message") || lower.startsWith("new message") || lower.startsWith("important message")) {
            return true
        }
        val app = EarTemplateFormatter.spokenAppLabel(candidate.packageName, candidate.appName)
        if (app != null && lower.contains(app.lowercase())) return true
        val sender = candidate.sender?.trim()?.takeIf { it.length >= 2 && EarLanguageGuard.isSafeEnglishSpeech(it) }
        if (sender != null && lower.contains(sender.lowercase())) return true
        return false
    }

    private suspend fun recordTranslatedPair(
        fingerprint: String,
        candidate: EarBriefingCandidate,
        english: String
    ) {
        if (!EarLanguageGuard.isSafeEnglishSpeech(english)) {
            Timber.w("event=ear_cache_write_blocked_non_english")
            return
        }
        if (fingerprint.isNotEmpty()) {
            putInMemoryCache(fingerprint, english)
        }
        if (ChineseCorpusProcessor.countCjkChars(candidate.sanitizedText) >= 2) {
            runCatching {
                corpusCache.recordBriefingTranslation(
                    chineseText = candidate.sanitizedText,
                    englishText = english,
                    sourcePackage = candidate.packageName,
                    sourceAppName = candidate.appName,
                    timestamp = candidate.postedAt
                )
            }.onFailure {
                Timber.w(it, "event=ear_corpus_writeback_failed")
            }
        }
    }

    @Synchronized
    private fun getFromMemoryCache(fingerprint: String): String? = memoryCache[fingerprint]

    @Synchronized
    private fun putInMemoryCache(fingerprint: String, english: String) {
        memoryCache[fingerprint] = english
    }

    @Synchronized
    private fun removeFromMemoryCache(fingerprint: String) {
        memoryCache.remove(fingerprint)
    }

    companion object {
        private const val MEMORY_CACHE_CAPACITY = 128
        const val DEFAULT_LOCAL_QUEUE_TIMEOUT_MILLIS = 1_500L
        const val DEFAULT_LOCAL_INFERENCE_TIMEOUT_MILLIS = 3_500L
        const val DEFAULT_REMOTE_TIMEOUT_MILLIS = 3_500L
        private const val MAX_LOCAL_OUTPUT_TOKENS = 96
        private const val MAX_REMOTE_OUTPUT_TOKENS = 96
    }
}
