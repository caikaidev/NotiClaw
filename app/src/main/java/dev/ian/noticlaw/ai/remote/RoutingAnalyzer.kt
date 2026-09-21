package dev.ian.noticlaw.ai.remote

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import kotlinx.coroutines.flow.StateFlow

/**
 * Routes model analysis to the user-configured remote endpoint when the build
 * allows it and the configuration is complete; otherwise falls back to the
 * local on-device model.
 */
class RoutingAnalyzer(
    private val remoteConfig: StateFlow<RemoteAiConfig>,
    private val remoteAnalyzer: NotificationAnalyzer,
    private val localAnalyzer: NotificationAnalyzer
) : NotificationAnalyzer {
    val isRemoteActive: Boolean
        get() = isRemoteActive(remoteConfig.value)

    override suspend fun analyze(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): AnalysisResult = activeAnalyzer().analyze(notification, rules)

    private fun activeAnalyzer(): NotificationAnalyzer =
        if (isRemoteActive) remoteAnalyzer else localAnalyzer

    companion object {
        fun isRemoteActive(config: RemoteAiConfig): Boolean =
            BuildConfig.REMOTE_AI_ENABLED && config.isUsable
    }
}
