package dev.ian.noticlaw.corpus

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.ai.local.LiteRtEngine
import dev.ian.noticlaw.ai.remote.ChatCompletionRequest
import dev.ian.noticlaw.ai.remote.ChatCompletionTransport
import dev.ian.noticlaw.ai.remote.RemoteAiConfig
import dev.ian.noticlaw.ai.remote.RoutingAnalyzer
import dev.ian.noticlaw.domain.corpus.VocalLabExportFormatter
import dev.ian.noticlaw.domain.corpus.VocalLabPhrase
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

/**
 * Converts locally collected Chinese utterances into complete VocalLab speaking phrases
 * (englishText, titleZh, ipaUs, ipaUk, focusHintZh, chunks, level) using NotiClaw's
 * imported on-device LiteRT-LM model (or the user-enabled dev remote model when active).
 */
class VocalLabCorpusSynthesizer(
    private val localEngine: LiteRtEngine,
    private val remoteConfig: StateFlow<RemoteAiConfig>,
    private val remoteTransport: ChatCompletionTransport,
    private val egressPolicy: DataEgressPolicy = DataEgressPolicy(
        remoteNetworkAllowed = BuildConfig.REMOTE_AI_ENABLED
    )
) {
    val isModelAvailable: Boolean
        get() = RoutingAnalyzer.isRemoteActive(remoteConfig.value) || localEngine.isReady

    suspend fun synthesizeBatch(chineseSentences: List<String>): List<VocalLabPhrase> {
        if (chineseSentences.isEmpty()) return emptyList()
        val prompt = VocalLabExportFormatter.buildConversionPrompt(chineseSentences)
        val rawResponse = completePrompt(prompt)
        val parsed = VocalLabExportFormatter.parseVocalLabJson(rawResponse)
        Timber.i(
            "event=vocallab_synthesis_completed input=%d parsed=%d",
            chineseSentences.size,
            parsed.size
        )
        return parsed
    }

    private suspend fun completePrompt(prompt: String): String {
        val remote = remoteConfig.value
        if (RoutingAnalyzer.isRemoteActive(remote)) {
            check(
                egressPolicy.isAllowed(
                    DataEgressRequest(
                        target = DataEgressTarget.NETWORK,
                        containsNotificationContent = true,
                        userInitiated = true
                    )
                )
            ) { "Network egress is not allowed in this build." }
            return remoteTransport.complete(
                ChatCompletionRequest(
                    endpoint = remote.chatCompletionsUrl,
                    apiKey = remote.apiKey,
                    model = remote.model,
                    prompt = prompt,
                    maxOutputTokens = MAX_REMOTE_OUTPUT_TOKENS
                )
            )
        }
        check(localEngine.isReady) {
            "No local model imported. Import a .litertlm model in Settings or use Copy AI Prompt."
        }
        return localEngine.generateFreeform(
            prompt = prompt,
            maxOutputTokens = MAX_LOCAL_OUTPUT_TOKENS
        )
    }

    private companion object {
        const val MAX_LOCAL_OUTPUT_TOKENS = 768
        const val MAX_REMOTE_OUTPUT_TOKENS = 1536
    }
}
