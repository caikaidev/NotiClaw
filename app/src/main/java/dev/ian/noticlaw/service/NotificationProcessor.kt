package dev.ian.noticlaw.service

import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.local.RawNotificationEntity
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
        val content = notification.displayContent()
        database.rawNotificationDao().insert(
            RawNotificationEntity(
                notificationKey = notification.key,
                packageName = notification.packageName,
                appName = notification.appName,
                title = notification.displayTitle(),
                content = content,
                observationStatus = notification.observation.status.name,
                observationReasons = notification.observation.reasons.joinToString("\n"),
                timestamp = notification.postedAt
            )
        )

        val decision = decisionPipeline.decide(
            notification = notification,
            rules = ruleProvider.rulesFor(notification)
        )
        val actionResult = runCatching {
            actionExecutor.execute(notification, decision)
        }.onFailure {
            Timber.w(it, "Notification action failed; the source notification was kept")
        }.getOrDefault(ActionDirective.KEEP)

        database.auditLogDao().insert(
            AuditLogEntity(
                packageName = notification.packageName,
                title = notification.displayTitle(),
                text = content,
                pluginName = decision.source.name,
                requestBody = buildObservationSummary(notification),
                responseBody = decision.summary,
                verdict = decision.priority.name,
                actionTaken = actionResult.name,
                observationStatus = notification.observation.status.name,
                decisionSource = decision.source.name,
                confidence = decision.confidence,
                reason = decision.reason,
                fallbackReason = decision.fallbackReason,
                timestamp = notification.postedAt
            )
        )

        Timber.i(
            "Processed notification package=%s observation=%s decision=%s source=%s action=%s",
            notification.packageName,
            notification.observation.status,
            decision.priority,
            decision.source,
            actionResult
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
