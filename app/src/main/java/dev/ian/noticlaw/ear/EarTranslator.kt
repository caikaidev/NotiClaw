package dev.ian.noticlaw.ear

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.CloudflareRelayConfig
import dev.ian.noticlaw.ai.remote.CloudflareRelayRequest
import dev.ian.noticlaw.ai.remote.CloudflareRelayTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarCloudEgressDecision
import dev.ian.noticlaw.domain.ear.EarCloudRedactor
import dev.ian.noticlaw.domain.ear.EarCloudSensitivityPolicy
import dev.ian.noticlaw.domain.ear.EarKeyPhraseExtractor
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarLearningRewriteParser
import dev.ian.noticlaw.domain.ear.EarPromptBuilder
import dev.ian.noticlaw.domain.ear.EarTemplateFormatter
import dev.ian.noticlaw.domain.ear.EarTranslationParser
import dev.ian.noticlaw.domain.ear.LearningRewriteOutput
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class TranslationSource {
    L0_CHARGE_TEMPLATE,
    L0_ENGLISH_PASSTHROUGH,
    L0_COMMON_PHRASE,
    L0_MEMORY_CACHE,
    L0_CORPUS_CACHE,
    L0_TRUNCATED_FALLBACK,
    L0_HIDDEN_CONTENT_NOTICE,
    L0_LEARNING_TEMPLATE,
    L1_LOCAL_MODEL,
    L1_LOCAL_TRUNCATED_COMPLETION,
    L2_CLOUDFLARE_RELAY,
    L2_CLOUDFLARE_TRUNCATED_COMPLETION,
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
    CLOUD_SENSITIVE_BLOCKED,
    CLOUD_UNAVAILABLE_OR_FAILED,
    REMOTE_DISABLED_OR_FAILED
}

data class EarTranslationResult(
    val englishText: String,
    val source: TranslationSource,
    val isDeterministicAlert: Boolean = false,
    val hasBuiltInLeadIn: Boolean = false,
    val keyPhrases: List<String> = emptyList()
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

    suspend fun recordLearningSentence(
        sourceText: String,
        englishText: String,
        keyPhrases: List<String>,
        sourcePackage: String,
        sourceAppName: String?,
        learningSource: String,
        timestamp: Long
    ) {
        recordBriefingTranslation(
            chineseText = sourceText,
            englishText = englishText,
            sourcePackage = sourcePackage,
            sourceAppName = sourceAppName,
            timestamp = timestamp
        )
    }
}

/**
 * Adaptive latency budget for on-device LiteRT-LM translation / A2-B1 learning rewrites.
 *
 * A fixed 3.5s budget timed out on warm GPU runs of 1.7B models (~4.1s). Scaling the
 * budget by model size and execution backend gives 1.7B+ models comfortable headroom
 * while staying well inside the 45s ear playback queue TTL.
 */
object LocalTranslationBudgetPolicy {
    const val DEFAULT_BUDGET_MILLIS = 6_000L
    const val MIN_BUDGET_MILLIS = 4_500L
    const val MAX_BUDGET_MILLIS = 10_000L
    const val SMALL_MODEL_BUDGET_MILLIS = 5_000L
    const val MEDIUM_MODEL_BUDGET_MILLIS = 6_500L
    const val LARGE_MODEL_BUDGET_MILLIS = 8_000L
    const val CPU_EXTRA_BUDGET_MILLIS = 2_000L

    private const val MIB = 1024L * 1024L
    const val SMALL_MODEL_MAX_BYTES = 750L * MIB
    const val MEDIUM_MODEL_MAX_BYTES = 1_843L * MIB // ~1.8 GiB

    fun resolveBudgetMillis(
        modelSizeBytes: Long?,
        backendName: String? = null
    ): Long {
        val base = when {
            modelSizeBytes == null || modelSizeBytes <= 0L -> DEFAULT_BUDGET_MILLIS
            modelSizeBytes <= SMALL_MODEL_MAX_BYTES -> SMALL_MODEL_BUDGET_MILLIS
            modelSizeBytes <= MEDIUM_MODEL_MAX_BYTES -> MEDIUM_MODEL_BUDGET_MILLIS
            else -> LARGE_MODEL_BUDGET_MILLIS
        }
        val cpuBonus = if (backendName.equals("CPU", ignoreCase = true)) CPU_EXTRA_BUDGET_MILLIS else 0L
        return (base + cpuBonus).coerceIn(MIN_BUDGET_MILLIS, MAX_BUDGET_MILLIS)
    }
}

/**
 * Tiered translator and A2-B1 learning rewriter for headphone broadcasts:
 * - L0: Charge templates (never LLM/cloud), hidden-content notices, clean English passthrough,
 *   common phrases, validated memory LRU, validated corpus DB cache, and deterministic
 *   truncated / learning templates.
 * - Cloud enhancement (optional): Local PII redaction (phone/amount/OTP/name/address) +
 *   sensitivity gate (financial/OTP/private chats stay local by default) -> Cloudflare Workers AI
 *   relay (`gemini.kaiye.im/generate`) with strict timeout and non-blocking circuit breaker.
 * - L1 Local on-device LiteRT-LM model serialized via [InferenceScheduler] with strict budget;
 *   skips immediately when cold and triggers async warm-up so playback never stalls.
 * - L2 Optional user-enabled OpenAI-compatible remote AI.
 *
 * Strict English invariant: every returned [EarTranslationResult.englishText] and every key phrase
 * passes [EarLanguageGuard.isSafeEnglishSpeech] (zero CJK characters).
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
    private val cloudflareConfig: StateFlow<CloudflareRelayConfig>? = null,
    private val cloudflareTransport: CloudflareRelayTransport? = null,
    private val localQueueTimeoutMillis: Long = DEFAULT_LOCAL_QUEUE_TIMEOUT_MILLIS,
    private val localInferenceTimeoutMillis: Long = DEFAULT_LOCAL_INFERENCE_TIMEOUT_MILLIS,
    private val localInferenceTimeoutProvider: (() -> Long)? = null,
    private val cloudflareTimeoutMillis: Long = DEFAULT_CLOUDFLARE_TIMEOUT_MILLIS,
    private val remoteTimeoutMillis: Long = DEFAULT_REMOTE_TIMEOUT_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val memoryCache = object : LinkedHashMap<String, LearningRewriteOutput>(
        MEMORY_CACHE_CAPACITY,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, LearningRewriteOutput>?
        ): Boolean = size > MEMORY_CACHE_CAPACITY
    }

    private val consecutiveCloudFailures = AtomicInteger(0)
    private val cloudCircuitOpenUntilMillis = AtomicLong(0L)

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
        // L0-1: Deterministic charge template — never send monetary amounts through any LLM or cloud.
        candidate.chargeAlert?.let { alert ->
            val formatted = EarTemplateFormatter.formatChargeAlert(alert, config.maskChargeAmounts)
            if (EarLanguageGuard.isSafeEnglishSpeech(formatted)) {
                return EarTranslationOutcome.Translated(
                    EarTranslationResult(
                        englishText = formatted,
                        source = TranslationSource.L0_CHARGE_TEMPLATE,
                        isDeterministicAlert = true,
                        hasBuiltInLeadIn = true,
                        keyPhrases = EarKeyPhraseExtractor.extract(formatted)
                    )
                )
            }
        }

        if (candidate.contentHidden) {
            val notice = EarTemplateFormatter.formatHiddenContentNotice(
                packageName = candidate.packageName,
                appLabel = candidate.appName,
                sender = candidate.sender,
                isHighPriority = candidate.priority == Priority.HIGH
            )
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = notice,
                    source = TranslationSource.L0_HIDDEN_CONTENT_NOTICE,
                    hasBuiltInLeadIn = true,
                    keyPhrases = EarKeyPhraseExtractor.extract(notice)
                )
            )
        }

        val sanitized = candidate.sanitizedText.trim()
        if (sanitized.isEmpty()) {
            return EarTranslationOutcome.Unavailable(TranslationUnavailableReason.EMPTY_INPUT)
        }

        // Truncated notifications require AI understanding & safe completion (or deterministic
        // incomplete-message degradation) rather than raw passthrough or corpus caching.
        if (candidate.truncation.isTruncated) {
            return handleTruncatedCandidate(candidate, config)
        }

        // L0-2: Already clean English (strictly zero CJK).
        if (EarTemplateFormatter.isPrimarilyEnglish(sanitized) && EarLanguageGuard.isSafeEnglishSpeech(sanitized)) {
            val clamped = EarTemplateFormatter.clampWords(
                sanitized,
                if (config.learningModeEnabled) {
                    EarTemplateFormatter.MAX_LEARNING_SPOKEN_WORDS
                } else {
                    EarTemplateFormatter.MAX_SPOKEN_WORDS
                }
            )
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = clamped,
                    source = TranslationSource.L0_ENGLISH_PASSTHROUGH,
                    keyPhrases = EarKeyPhraseExtractor.extract(clamped)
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
                        source = TranslationSource.L0_COMMON_PHRASE,
                        keyPhrases = EarKeyPhraseExtractor.extract(phrase)
                    )
                )
            }

        val fingerprint = ChineseCorpusProcessor.buildFingerprint(sanitized)
        if (fingerprint.isNotEmpty()) {
            // L0-4: Validated in-memory LRU cache.
            getFromMemoryCache(fingerprint)?.let { cached ->
                if (EarLanguageGuard.isSafeEnglishSpeech(cached.sentence)) {
                    return EarTranslationOutcome.Translated(
                        EarTranslationResult(
                            englishText = cached.sentence,
                            source = TranslationSource.L0_MEMORY_CACHE,
                            keyPhrases = cached.keyPhrases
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
                val clamped = EarTemplateFormatter.clampWords(
                    corpusEnglish,
                    if (config.learningModeEnabled) {
                        EarTemplateFormatter.MAX_LEARNING_SPOKEN_WORDS
                    } else {
                        EarTemplateFormatter.MAX_SPOKEN_WORDS
                    }
                )
                if (EarLanguageGuard.isSafeEnglishSpeech(clamped)) {
                    val phrases = EarKeyPhraseExtractor.extract(clamped)
                    putInMemoryCache(fingerprint, LearningRewriteOutput(clamped, phrases))
                    return EarTranslationOutcome.Translated(
                        EarTranslationResult(
                            englishText = clamped,
                            source = TranslationSource.L0_CORPUS_CACHE,
                            keyPhrases = phrases
                        )
                    )
                } else {
                    Timber.w("event=ear_cache_rejected_non_english source=corpus")
                }
            }
        }

        // Cloud Enhancement (Redacted + Non-Sensitive Only): Cloudflare Workers AI relay.
        // Never blocks playback: skips instantly if unconfigured, sensitive, or circuit-open.
        val cloudAttempt = tryCloudflareRelay(
            candidate = candidate,
            config = config,
            isTruncated = false
        )
        if (cloudAttempt is ModelAttempt.Success) {
            recordTranslatedPair(
                fingerprint = fingerprint,
                candidate = candidate,
                output = cloudAttempt.output,
                learningSource = TranslationSource.L2_CLOUDFLARE_RELAY.name
            )
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = cloudAttempt.output.sentence,
                    source = TranslationSource.L2_CLOUDFLARE_RELAY,
                    keyPhrases = cloudAttempt.output.keyPhrases
                )
            )
        }

        // L1: Local on-device LiteRT-LM model (only when warm/loaded; cold triggers async warm-up and skips).
        val appLabel = EarTemplateFormatter.spokenAppLabel(candidate.packageName, candidate.appName)
        val localPrompt = if (config.learningModeEnabled) {
            EarPromptBuilder.buildLearningRewritePrompt(
                sanitizedText = sanitized,
                sourceAppLabel = appLabel
            )
        } else {
            EarPromptBuilder.buildTranslationPrompt(sanitized)
        }
        val localAttempt = tryLocalModel(
            prompt = localPrompt,
            learningMode = config.learningModeEnabled,
            rejectTrailingEllipsis = false
        )
        if (localAttempt is ModelAttempt.Success) {
            recordTranslatedPair(
                fingerprint = fingerprint,
                candidate = candidate,
                output = localAttempt.output,
                learningSource = TranslationSource.L1_LOCAL_MODEL.name
            )
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = localAttempt.output.sentence,
                    source = TranslationSource.L1_LOCAL_MODEL,
                    keyPhrases = localAttempt.output.keyPhrases
                )
            )
        }

        // L2: Optional user-configured Remote AI (explicit opt-in + redacted + non-sensitive).
        val remotePrompt = if (config.learningModeEnabled) {
            val redacted = EarCloudRedactor.redactForCloud(sanitized, candidate.sender)
            EarPromptBuilder.buildLearningRewritePrompt(
                sanitizedText = redacted.redactedText.ifBlank { sanitized },
                sourceAppLabel = appLabel
            )
        } else {
            localPrompt
        }
        val remoteAttempt = tryRemoteModel(
            prompt = remotePrompt,
            config = config,
            learningMode = config.learningModeEnabled,
            rejectTrailingEllipsis = false
        )
        if (remoteAttempt is ModelAttempt.Success) {
            recordTranslatedPair(
                fingerprint = fingerprint,
                candidate = candidate,
                output = remoteAttempt.output,
                learningSource = TranslationSource.L2_REMOTE_MODEL.name
            )
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = remoteAttempt.output.sentence,
                    source = TranslationSource.L2_REMOTE_MODEL,
                    keyPhrases = remoteAttempt.output.keyPhrases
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

        // Try redacted Cloudflare relay first if enabled & non-sensitive.
        val cloudAttempt = tryCloudflareRelay(
            candidate = candidate,
            config = config,
            isTruncated = true
        )
        if (cloudAttempt is ModelAttempt.Success) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = cloudAttempt.output.sentence,
                    source = TranslationSource.L2_CLOUDFLARE_TRUNCATED_COMPLETION,
                    hasBuiltInLeadIn = hasSelfContainedLeadIn(cloudAttempt.output.sentence, candidate),
                    keyPhrases = cloudAttempt.output.keyPhrases
                )
            )
        }

        val localPrompt = if (config.learningModeEnabled) {
            EarPromptBuilder.buildTruncatedLearningPrompt(
                sourceLabel = sourceLabel,
                sanitizedTitle = candidate.sanitizedTitle,
                sanitizedContext = candidate.sanitizedContext,
                sanitizedFragment = fragment,
                reasons = candidate.truncation.reasons
            )
        } else {
            EarPromptBuilder.buildTruncatedUnderstandingPrompt(
                sourceLabel = sourceLabel,
                sanitizedTitle = candidate.sanitizedTitle,
                sanitizedContext = candidate.sanitizedContext,
                sanitizedFragment = fragment,
                reasons = candidate.truncation.reasons
            )
        }

        val localAttempt = tryLocalModel(
            prompt = localPrompt,
            learningMode = config.learningModeEnabled,
            rejectTrailingEllipsis = true
        )
        if (localAttempt is ModelAttempt.Success) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = localAttempt.output.sentence,
                    source = TranslationSource.L1_LOCAL_TRUNCATED_COMPLETION,
                    hasBuiltInLeadIn = hasSelfContainedLeadIn(localAttempt.output.sentence, candidate),
                    keyPhrases = localAttempt.output.keyPhrases
                )
            )
        }

        // For optional remote fallback, never send the real sender name over the network.
        val remoteSourceLabel = EarTemplateFormatter.spokenAppLabel(candidate.packageName, candidate.appName)
        val remoteTitle = candidate.sanitizedTitle?.takeUnless { title ->
            candidate.sender != null && title.equals(candidate.sender, ignoreCase = true)
        }
        val redactedFragment = EarCloudRedactor.redactForCloud(fragment, candidate.sender).redactedText
            .ifBlank { fragment }
        val remotePrompt = if (config.learningModeEnabled) {
            EarPromptBuilder.buildTruncatedLearningPrompt(
                sourceLabel = remoteSourceLabel,
                sanitizedTitle = remoteTitle,
                sanitizedContext = candidate.sanitizedContext,
                sanitizedFragment = redactedFragment,
                reasons = candidate.truncation.reasons
            )
        } else {
            EarPromptBuilder.buildTruncatedUnderstandingPrompt(
                sourceLabel = remoteSourceLabel,
                sanitizedTitle = remoteTitle,
                sanitizedContext = candidate.sanitizedContext,
                sanitizedFragment = fragment,
                reasons = candidate.truncation.reasons
            )
        }
        val remoteAttempt = tryRemoteModel(
            prompt = remotePrompt,
            config = config,
            learningMode = config.learningModeEnabled,
            rejectTrailingEllipsis = true
        )
        if (remoteAttempt is ModelAttempt.Success) {
            return EarTranslationOutcome.Translated(
                EarTranslationResult(
                    englishText = remoteAttempt.output.sentence,
                    source = TranslationSource.L2_REMOTE_TRUNCATED_COMPLETION,
                    hasBuiltInLeadIn = hasSelfContainedLeadIn(remoteAttempt.output.sentence, candidate),
                    keyPhrases = remoteAttempt.output.keyPhrases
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
                hasBuiltInLeadIn = true,
                keyPhrases = EarKeyPhraseExtractor.extract(fallback)
            )
        )
    }

    private sealed interface ModelAttempt {
        data class Success(val output: LearningRewriteOutput) : ModelAttempt
        data class Failed(val reason: TranslationUnavailableReason) : ModelAttempt
    }

    private suspend fun tryCloudflareRelay(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig,
        isTruncated: Boolean
    ): ModelAttempt {
        if (!BuildConfig.REMOTE_AI_ENABLED) {
            return ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        }
        val cfConfig = cloudflareConfig?.value ?: return ModelAttempt.Failed(
            TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED
        )
        val transport = cloudflareTransport ?: return ModelAttempt.Failed(
            TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED
        )
        if (!cfConfig.isUsable) {
            return ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        }

        val now = clock()
        if (now < cloudCircuitOpenUntilMillis.get()) {
            Timber.i("event=ear_cf_relay_skipped reason=circuit_open")
            return ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        }

        val sensitivity = EarCloudSensitivityPolicy.evaluate(
            candidate = candidate,
            allowPrivateChatsToCloud = config.allowCloudPrivateChats
        )
        if (sensitivity is EarCloudEgressDecision.Blocked) {
            Timber.i(
                "event=ear_cf_relay_blocked_sensitive category=%s package=%s",
                sensitivity.category.name.lowercase(),
                candidate.packageName
            )
            return ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_SENSITIVE_BLOCKED)
        }

        val policyAllowed = DataEgressPolicy(remoteNetworkAllowed = cfConfig.isUsable).isAllowed(
            DataEgressRequest(
                target = DataEgressTarget.NETWORK,
                containsNotificationContent = true,
                userInitiated = false
            )
        )
        if (!policyAllowed) {
            return ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        }

        val baseText = if (isTruncated) {
            candidate.truncation.cleanedFragment.ifBlank { candidate.sanitizedText }
        } else {
            candidate.sanitizedText
        }
        val redaction = EarCloudRedactor.redactForCloud(
            rawText = baseText,
            senderName = candidate.sender
        )
        if (redaction.redactedText.isBlank()) {
            return ModelAttempt.Failed(TranslationUnavailableReason.EMPTY_INPUT)
        }

        val remoteAppLabel = EarTemplateFormatter.spokenAppLabel(candidate.packageName, candidate.appName)
        val prompt = if (isTruncated) {
            val safeTitle = candidate.sanitizedTitle
                ?.takeUnless { candidate.sender != null && it.equals(candidate.sender, ignoreCase = true) }
                ?.let { EarCloudRedactor.redactForCloud(it, candidate.sender).redactedText }
            val safeContext = candidate.sanitizedContext
                ?.let { EarCloudRedactor.redactForCloud(it, candidate.sender).redactedText }
            EarPromptBuilder.buildTruncatedLearningPrompt(
                sourceLabel = remoteAppLabel,
                sanitizedTitle = safeTitle,
                sanitizedContext = safeContext,
                sanitizedFragment = redaction.redactedText,
                reasons = candidate.truncation.reasons
            )
        } else {
            EarPromptBuilder.buildLearningRewritePrompt(
                sanitizedText = redaction.redactedText,
                sourceAppLabel = remoteAppLabel
            )
        }

        val startedAt = clock()
        return try {
            val raw = withTimeout(cloudflareTimeoutMillis) {
                transport.generate(
                    CloudflareRelayRequest(
                        endpoint = cfConfig.normalizedEndpoint,
                        relayToken = cfConfig.relayToken,
                        model = cfConfig.normalizedModel,
                        prompt = prompt,
                        maxTokens = MAX_CLOUDFLARE_OUTPUT_TOKENS
                    )
                )
            }
            val latencyMs = (clock() - startedAt).coerceAtLeast(0L)
            val parsed = parseModelOutput(
                raw = raw,
                learningMode = true,
                rejectTrailingEllipsis = isTruncated
            )
            if (parsed != null && EarLanguageGuard.isSafeEnglishSpeech(parsed.sentence)) {
                consecutiveCloudFailures.set(0)
                cloudCircuitOpenUntilMillis.set(0L)
                Timber.i(
                    "event=ear_cf_relay_ok latencyMs=%d redactedFields=%d phrases=%d",
                    latencyMs,
                    redaction.redactedFields.size,
                    parsed.keyPhrases.size
                )
                ModelAttempt.Success(parsed)
            } else {
                Timber.w(
                    "event=ear_cf_relay_output_rejected latencyMs=%d cjk=%s",
                    latencyMs,
                    EarLanguageGuard.containsCjk(raw)
                )
                ModelAttempt.Failed(
                    if (EarLanguageGuard.containsCjk(raw)) {
                        TranslationUnavailableReason.OUTPUT_REJECTED_NON_ENGLISH
                    } else {
                        TranslationUnavailableReason.OUTPUT_UNPARSEABLE
                    }
                )
            }
        } catch (timeout: TimeoutCancellationException) {
            recordCloudFailure()
            Timber.w("event=ear_cf_relay_timeout budgetMs=%d", cloudflareTimeoutMillis)
            ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            recordCloudFailure()
            Timber.w(failure, "event=ear_cf_relay_failed")
            ModelAttempt.Failed(TranslationUnavailableReason.CLOUD_UNAVAILABLE_OR_FAILED)
        }
    }

    private fun recordCloudFailure() {
        val count = consecutiveCloudFailures.incrementAndGet()
        if (count >= CLOUD_CIRCUIT_BREAKER_THRESHOLD) {
            cloudCircuitOpenUntilMillis.set(clock() + CLOUD_CIRCUIT_COOLDOWN_MILLIS)
            Timber.w("event=ear_cf_relay_circuit_opened failures=%d cooldownMs=%d", count, CLOUD_CIRCUIT_COOLDOWN_MILLIS)
        }
    }

    private suspend fun tryLocalModel(
        prompt: String,
        learningMode: Boolean,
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
        val effectiveInferenceTimeoutMillis = (
            localInferenceTimeoutProvider?.invoke() ?: localInferenceTimeoutMillis
        ).coerceAtLeast(1L)
        val result = inferenceScheduler.run(
            queueTimeout = localQueueTimeoutMillis,
            inferenceTimeout = effectiveInferenceTimeoutMillis
        ) {
            localEngine.generateFreeform(
                prompt = prompt,
                maxOutputTokens = MAX_LOCAL_OUTPUT_TOKENS
            )
        }
        return result.fold(
            onSuccess = { raw ->
                val parsed = parseModelOutput(
                    raw = raw,
                    learningMode = learningMode,
                    rejectTrailingEllipsis = rejectTrailingEllipsis
                )
                if (parsed != null && EarLanguageGuard.isSafeEnglishSpeech(parsed.sentence)) {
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
                        Timber.w(
                            "event=ear_local_translation_timeout budgetMs=%d backend=%s",
                            effectiveInferenceTimeoutMillis,
                            localEngine.activeBackendName ?: "unknown"
                        )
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
        learningMode: Boolean,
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
            val parsed = parseModelOutput(
                raw = raw,
                learningMode = learningMode,
                rejectTrailingEllipsis = rejectTrailingEllipsis
            )
            if (parsed != null && EarLanguageGuard.isSafeEnglishSpeech(parsed.sentence)) {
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

    private fun parseModelOutput(
        raw: String,
        learningMode: Boolean,
        rejectTrailingEllipsis: Boolean
    ): LearningRewriteOutput? {
        return if (learningMode) {
            EarLearningRewriteParser.parse(raw, rejectTrailingEllipsis = rejectTrailingEllipsis)
        } else {
            EarTranslationParser.parse(raw, rejectTrailingEllipsis = rejectTrailingEllipsis)?.let { text ->
                LearningRewriteOutput(
                    sentence = text,
                    keyPhrases = EarKeyPhraseExtractor.extract(text)
                )
            }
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
        if (
            lower.startsWith("incomplete message") ||
            lower.startsWith("new message") ||
            lower.startsWith("important message") ||
            lower.startsWith("you have ")
        ) {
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
        output: LearningRewriteOutput,
        learningSource: String
    ) {
        if (!EarLanguageGuard.isSafeEnglishSpeech(output.sentence)) {
            Timber.w("event=ear_cache_write_blocked_non_english")
            return
        }
        if (fingerprint.isNotEmpty()) {
            putInMemoryCache(fingerprint, output)
        }
        if (ChineseCorpusProcessor.countCjkChars(candidate.sanitizedText) >= 2) {
            runCatching {
                corpusCache.recordLearningSentence(
                    sourceText = candidate.sanitizedText,
                    englishText = output.sentence,
                    keyPhrases = output.keyPhrases,
                    sourcePackage = candidate.packageName,
                    sourceAppName = candidate.appName,
                    learningSource = learningSource,
                    timestamp = candidate.postedAt
                )
            }.onFailure {
                Timber.w(it, "event=ear_corpus_writeback_failed")
            }
        }
    }

    @Synchronized
    private fun getFromMemoryCache(fingerprint: String): LearningRewriteOutput? = memoryCache[fingerprint]

    @Synchronized
    private fun putInMemoryCache(fingerprint: String, output: LearningRewriteOutput) {
        memoryCache[fingerprint] = output
    }

    @Synchronized
    private fun removeFromMemoryCache(fingerprint: String) {
        memoryCache.remove(fingerprint)
    }

    companion object {
        private const val MEMORY_CACHE_CAPACITY = 128
        const val DEFAULT_LOCAL_QUEUE_TIMEOUT_MILLIS = 1_500L
        const val DEFAULT_LOCAL_INFERENCE_TIMEOUT_MILLIS = LocalTranslationBudgetPolicy.DEFAULT_BUDGET_MILLIS
        const val DEFAULT_CLOUDFLARE_TIMEOUT_MILLIS = 3_500L
        const val DEFAULT_REMOTE_TIMEOUT_MILLIS = 3_500L
        private const val MAX_LOCAL_OUTPUT_TOKENS = 128
        private const val MAX_CLOUDFLARE_OUTPUT_TOKENS = 128
        private const val MAX_REMOTE_OUTPUT_TOKENS = 128
        private const val CLOUD_CIRCUIT_BREAKER_THRESHOLD = 3
        private const val CLOUD_CIRCUIT_COOLDOWN_MILLIS = 60_000L
    }
}
