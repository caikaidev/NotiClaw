package dev.ian.noticlaw.ai.remote

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.ai.local.ModelResponseParser
import dev.ian.noticlaw.ai.local.PromptBuilder
import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber

/**
 * Sends notification content to the user-configured OpenAI-compatible endpoint.
 * Only reachable in distributions compiled with REMOTE_AI_ENABLED; the egress
 * policy check below is defense in depth on top of the build flag.
 */
class RemoteChatAnalyzer(
    private val remoteConfig: StateFlow<RemoteAiConfig>,
    private val transport: ChatCompletionTransport,
    private val promptBuilder: PromptBuilder = PromptBuilder(),
    private val responseParser: ModelResponseParser = ModelResponseParser(),
    private val maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    private val egressPolicy: DataEgressPolicy = DataEgressPolicy(
        remoteNetworkAllowed = BuildConfig.REMOTE_AI_ENABLED
    )
) : NotificationAnalyzer {
    override suspend fun analyze(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): AnalysisResult {
        val config = remoteConfig.value
        check(config.isUsable) { "Remote model is not configured or disabled." }
        check(
            egressPolicy.isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.NETWORK,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        ) { "Network egress of notification content is not allowed in this build." }

        Timber.i("event=remote_analysis_started model=%s", config.model)
        val content = transport.complete(
            ChatCompletionRequest(
                endpoint = config.chatCompletionsUrl,
                apiKey = config.apiKey,
                model = config.model,
                prompt = promptBuilder.build(notification, rules),
                maxOutputTokens = maxOutputTokens
            )
        )
        Timber.i(
            "event=remote_analysis_completed model=%s responseChars=%d",
            config.model,
            content.length
        )
        return responseParser.parse(content).copy(source = DecisionSource.REMOTE_MODEL)
    }

    companion object {
        const val DEFAULT_MAX_OUTPUT_TOKENS = 256
    }
}
