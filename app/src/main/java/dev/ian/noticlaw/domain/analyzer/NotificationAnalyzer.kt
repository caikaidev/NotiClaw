package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules

interface NotificationAnalyzer {
    suspend fun analyze(
        notification: NormalizedNotification,
        rules: AnalysisRules
    ): AnalysisResult
}
