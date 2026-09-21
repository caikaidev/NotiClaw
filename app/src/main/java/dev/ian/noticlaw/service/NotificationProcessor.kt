package dev.ian.noticlaw.service

import android.os.SystemClock
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.local.RawNotificationEntity
import dev.ian.noticlaw.diagnostics.NormalizedNotificationJson
import dev.ian.noticlaw.domain.action.NotificationActionExecutor
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.NotificationDecisionPipeline
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.RuleProvider
import timber.log.Timber

class NotificationProcessor(
    private val database: NotiClawDatabase,
    private val ruleProvider: RuleProvider,
    private val decisionPipeline: NotificationDecisionPipeline,
    private val actionExecutor: NotificationActionExecutor
) {
    suspend fun process(notification: NormalizedNotification) {
        val processingStartedAt = System.currentTimeMillis()
        val processingStartedElapsed = SystemClock.elapsedRealtime()
        val content = notification.displayContent()
        Timber.i(
            "event=processing_started package=%s key=%s postedAt=%d capturedAt=%d observation=%s contentChars=%d",
            notification.packageName,
            notification.key,
            notification.postedAt,
            processingStartedAt,
            notification.observation.status,
            content.length
        )
        val rawId = database.rawNotificationDao().insert(
            RawNotificationEntity(
                notificationKey = notification.key,
                packageName = notification.packageName,
                appName = notification.appName,
                title = notification.displayTitle(),
                content = content,
                observationStatus = notification.observation.status.name,
                observationReasons = notification.observation.reasons.joinToString("\n"),
                normalizedPayload = NormalizedNotificationJson.encode(notification),
                capturedAt = processingStartedAt,
                timestamp = notification.postedAt
            )
        )
        Timber.d(
            "event=raw_notification_stored package=%s key=%s rawId=%d",
            notification.packageName,
            notification.key,
            rawId
        )

        val decision = decisionPipeline.decide(
            notification = notification,
            rules = ruleProvider.rulesFor(notification)
        )
        Timber.i(
            "event=decision_completed package=%s key=%s priority=%s source=%s confidence=%.3f requestedAction=%s fallback=%s",
            notification.packageName,
            notification.key,
            decision.priority,
            decision.source,
            decision.confidence,
            decision.action,
            decision.fallbackReason ?: "none"
        )
        val actionResult = runCatching {
            actionExecutor.execute(notification, decision)
        }.onFailure {
            Timber.w(
                it,
                "event=notification_action_failed package=%s key=%s requestedAction=%s",
                notification.packageName,
                notification.key,
                decision.action
            )
        }.getOrDefault(ActionDirective.KEEP)

        val processingDurationMillis = SystemClock.elapsedRealtime() - processingStartedElapsed
        val auditId = database.auditLogDao().insert(
            AuditLogEntity(
                notificationKey = notification.key,
                rawNotificationId = rawId,
                packageName = notification.packageName,
                title = notification.displayTitle(),
                text = content,
                pluginName = decision.source.name,
                requestBody = buildObservationSummary(notification),
                responseBody = decision.summary,
                verdict = decision.priority.name,
                requestedAction = decision.action.name,
                actionTaken = actionResult.name,
                observationStatus = notification.observation.status.name,
                decisionSource = decision.source.name,
                confidence = decision.confidence,
                reason = decision.reason,
                fallbackReason = decision.fallbackReason,
                processingStartedAt = processingStartedAt,
                processingDurationMillis = processingDurationMillis,
                modelDurationMillis = decision.modelDurationMillis,
                timestamp = notification.postedAt
            )
        )

        Timber.i(
            "event=processing_completed package=%s key=%s rawId=%d auditId=%d observation=%s decision=%s source=%s action=%s durationMs=%d",
            notification.packageName,
            notification.key,
            rawId,
            auditId,
            notification.observation.status,
            decision.priority,
            decision.source,
            actionResult,
            processingDurationMillis
        )
    }

    private fun buildObservationSummary(notification: NormalizedNotification): String =
        buildString {
            appendLine("Text: ${notification.observation.textAvailable}")
            appendLine("Messaging history: ${notification.observation.messagingHistoryAvailable}")
            appendLine("Media: ${notification.observation.mediaAvailable}")
            appendLine("Custom RemoteViews: ${notification.observation.customRemoteViews}")
            append("Source possibly truncated: ${notification.observation.possiblyTruncated}")
        }
}
