package dev.ian.noticlaw.ear

import dev.ian.noticlaw.ai.local.InferenceScheduler
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.domain.corpus.ChineseCorpusProcessor
import dev.ian.noticlaw.domain.ear.EarBriefingCandidate
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarPromptBuilder
import dev.ian.noticlaw.domain.ear.EarTemplateFormatter
import dev.ian.noticlaw.domain.ear.EarTranslationParser
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

enum class TranslationSource {
    L0_CHARGE_TEMPLATE,
    L0_ENGLISH_PASSTHROUGH,
    L0_COMMON_PHRASE,
    L0_MEMORY_CACHE,
    L0_CORPUS_CACHE,
    L1_LOCAL_MODEL,
    L2_REMOTE_MODEL
}

data class EarTranslationResult(
    val englishText: String,
    val source: TranslationSource,
    val isDeterministicAlert: Boolean = false
)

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
 * Tiered translator for ear briefings:
 * - L0: Charge templates (never LLM), English passthrough, common phrases, memory LRU, corpus DB cache.
 * - L1: Warm local LiteRT-LM model serialized via [InferenceScheduler]; skips when cold and triggers warm-up.
 * - L2: Optional user-enabled remote AI (only when explicitly allowed in Ear settings and egress policy).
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
    }
) {
    private val memoryCache = object : LinkedHashMap<String, String>(MEMORY_CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MEMORY_CACHE_CAPACITY
    }

    suspend fun translate(
        candidate: EarBriefingCandidate,
        config: EarBriefingConfig
    ): EarTranslationResult? {
        // L0-1: Deterministic charge template — never send monetary amounts through an LLM.
        candidate.chargeAlert?.let { alert ->
            return EarTranslationResult(
                englishText = EarTemplateFormatter.formatChargeAlert(alert, config.maskChargeAmounts),
                source = TranslationSource.L0_CHARGE_TEMPLATE,
                isDeterministicAlert = true
            )
        }

        val sanitized = candidate.sanitizedText.trim()
        if (sanitized.isEmpty()) return null

        // L0-2: Already English.
        if (EarTemplateFormatter.isPrimarilyEnglish(sanitized)) {
            return EarTranslationResult(
                englishText = EarTemplateFormatter.clampWords(sanitized),
                source = TranslationSource.L0_ENGLISH_PASSTHROUGH
            )
        }

        // L0-3: Common short phrase lookup.
        EarTemplateFormatter.lookupCommonPhrase(sanitized)?.let { phrase ->
            return EarTranslationResult(
                englishText = phrase,
                source = TranslationSource.L0_COMMON_PHRASE
            )
        }

        val fingerprint = ChineseCorpusProcessor.buildFingerprint(sanitized)
        if (fingerprint.isNotEmpty()) {
            // L0-4: In-memory LRU cache.
            getFromMemoryCache(fingerprint)?.let { cached ->
                return EarTranslationResult(
                    englishText = cached,
                    source = TranslationSource.L0_MEMORY_CACHE
                )
            }
            // L0-5: Shared corpus_entries translation cache.
            val corpusEnglish = runCatching { corpusCache.findEnglishByFingerprint(fingerprint) }
                .onFailure { Timber.w(it, "event=ear_corpus_cache_lookup_failed") }
                .getOrNull()
                ?.trim()
                ?.takeIf(String::isNotEmpty)
            if (corpusEnglish != null) {
                putInMemoryCache(fingerprint, corpusEnglish)
                return EarTranslationResult(
                    englishText = EarTemplateFormatter.clampWords(corpusEnglish),
                    source = TranslationSource.L0_CORPUS_CACHE
                )
            }
        }

        // L1: Local on-device LiteRT-LM model (only when warm/loaded; cold triggers async warm-up and skips).
        val localTranslated = tryLocalModel(sanitized)
        if (localTranslated != null) {
            recordTranslatedPair(fingerprint, candidate, localTranslated)
            return EarTranslationResult(
                englishText = localTranslated,
                source = TranslationSource.L1_LOCAL_MODEL
            )
        }

        // L2: Optional Remote AI (explicit opt-in in Ear settings + Remote AI active + DataEgressPolicy).
        val remoteTranslated = tryRemoteModel(sanitized, config)
        if (remoteTranslated != null) {
            recordTranslatedPair(fingerprint, candidate, remoteTranslated)
            return EarTranslationResult(
                englishText = remoteTranslated,
                source = TranslationSource.L2_REMOTE_MODEL
            )
        }

        return null
    }

    private suspend fun tryLocalModel(sanitizedText: String): String? {
        if (!localEngine.isReady) return null
        if (!localEngine.isLoaded) {
            Timber.i("event=ear_local_model_cold_skip")
            onLocalModelCold()
            return null
        }
        val prompt = EarPromptBuilder.buildTranslationPrompt(sanitizedText)
        val result = inferenceScheduler.run(queueTimeout = LOCAL_QUEUE_TIMEOUT_MILLIS) {
            localEngine.generateFreeform(
                prompt = prompt,
                maxOutputTokens = MAX_LOCAL_OUTPUT_TOKENS
            )
        }
        return result.fold(
            onSuccess = { raw ->
                EarTranslationParser.parse(raw).also { parsed ->
                    if (parsed == null) {
                        Timber.w("event=ear_local_translation_unparseable chars=%d", raw.length)
                    }
                }
            },
            onFailure = { failure ->
                if (failure is CancellationException) throw failure
                Timber.w(failure, "event=ear_local_translation_failed")
                null
            }
        )
    }

    private suspend fun tryRemoteModel(
        sanitizedText: String,
        config: EarBriefingConfig
    ): String? {
        if (!config.allowRemoteTranslation) return null
        val remote = remoteConfig.value
        if (!RoutingAnalyzer.isRemoteActive(remote)) return null
        val allowed = egressPolicyProvider().isAllowed(
            DataEgressRequest(
                target = DataEgressTarget.NETWORK,
                containsNotificationContent = true,
                userInitiated = false
            )
        )
        if (!allowed) return null

        // Send only PII-redacted body text; never include sender real name.
        val prompt = EarPromptBuilder.buildTranslationPrompt(sanitizedText)
        return try {
            val raw = remoteTransport.complete(
                ChatCompletionRequest(
                    endpoint = remote.chatCompletionsUrl,
                    apiKey = remote.apiKey,
                    model = remote.model,
                    prompt = prompt,
                    maxOutputTokens = MAX_REMOTE_OUTPUT_TOKENS
                )
            )
            EarTranslationParser.parse(raw)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            Timber.w(failure, "event=ear_remote_translation_failed")
            null
        }
    }

    private suspend fun recordTranslatedPair(
        fingerprint: String,
        candidate: EarBriefingCandidate,
        english: String
    ) {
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

    private companion object {
        const val MEMORY_CACHE_CAPACITY = 128
        const val LOCAL_QUEUE_TIMEOUT_MILLIS = 3_000L
        const val MAX_LOCAL_OUTPUT_TOKENS = 96
        const val MAX_REMOTE_OUTPUT_TOKENS = 96
    }
}
