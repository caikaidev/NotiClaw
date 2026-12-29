package dev.ian.noticlaw.service

import android.os.SystemClock
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.data.local.RawNotificationEntity
import dev.ian.noticlaw.diagnostics.NormalizedNotificationJson
import dev.ian.noticlaw.domain.action.NotificationActionExecutor
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DeferredModelAnalyzer
import dev.ian.noticlaw.domain.analyzer.DeferredModelRequest
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.plugin.PluginAuditFormat
import dev.ian.noticlaw.domain.plugin.PluginOrchestrator
import dev.ian.noticlaw.domain.plugin.PostActionContext
import dev.ian.noticlaw.domain.rules.RuleProvider
import dev.ian.noticlaw.forward.ChargeAlertNotifier
import dev.ian.noticlaw.forward.ForwardAuditRecorder
import dev.ian.noticlaw.forward.ForwardAuditState
import dev.ian.noticlaw.forward.ForwardCoordinator
import dev.ian.noticlaw.forward.ForwardStatus
import dev.ian.noticlaw.plugin.ForwardSinkPlugin
import timber.log.Timber

class NotificationProcessor(
    private val database: NotiClawDatabase,
    private val ruleProvider: RuleProvider,
    private val pluginOrchestrator: PluginOrchestrator,
    private val actionExecutor: NotificationActionExecutor,
    private val forwardCoordinator: ForwardCoordinator? = null,
    private val forwardSinkPlugin: ForwardSinkPlugin? = null,
    private val isForwardSinkEnabled: () -> Boolean = { true },
    private val chargeAlertNotifier: ChargeAlertNotifier? = null,
    private val deferredModelAnalyzer: DeferredModelAnalyzer? = null,
    private val onDeferredDecision: ((NormalizedNotification, NotificationDecision) -> Unit)? = null,
    private val deduplicator: NotificationDeduplicator? = null,
    private val isSmsSource: (String) -> Boolean = { false },
    private val awaitDeduplicatorReady: suspend () -> Unit = {},
    private val onDeduplicated: ((NormalizedNotification, DeduplicationReason) -> Unit)? = null
) {
    suspend fun process(notification: NormalizedNotification) {
        if (deduplicator != null) {
            awaitDeduplicatorReady()
            val duplicateReason = deduplicator.tryAcquire(
                notification = notification,
                isSmsSource = isSmsSource(notification.packageName)
            )
            if (duplicateReason != null) {
                Timber.i(
                    "event=notification_deduplicated reason=%s package=%s key=%s postedAt=%d",
                    duplicateReason.code,
                    notification.packageName,
                    notification.key,
                    notification.postedAt
                )
                onDeduplicated?.invoke(notification, duplicateReason)
                return
            }
        }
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

        // Stages 1 & 2: Serial Enrichers -> Serial Decision Plugins (short-circuit & conflict resolution)
        val rules = ruleProvider.rulesFor(notification)
        val pipelineResult = pluginOrchestrator.runDecisionPipeline(
            notification = notification,
            rules = rules
        )
        val enrichedNotification = pipelineResult.enrichedNotification
        val decision = pipelineResult.decision
        Timber.i(
            "event=decision_completed package=%s key=%s priority=%s source=%s plugin=%s confidence=%.3f requestedAction=%s fallback=%s",
            enrichedNotification.packageName,
            enrichedNotification.key,
            decision.priority,
            decision.source,
            pipelineResult.winningPluginId,
            decision.confidence,
            decision.action,
            decision.fallbackReason ?: "none"
        )

        val forwardPlan = if (isForwardSinkEnabled()) {
            runCatching { forwardCoordinator?.plan(enrichedNotification, decision) }
                .onFailure { Timber.w(it, "event=forward_plan_failed key=%s", notification.key) }
                .getOrNull()
        } else {
            null
        }
        // Local only, and independent of forwarding, so a debit is seen even with forwarding off.
        chargeAlertNotifier?.let { notifier ->
            runCatching { notifier.maybeNotify(enrichedNotification) }
                .onSuccess { alert ->
                    if (alert != null) {
                        Timber.i("event=charge_alert_posted key=%s kind=%s", notification.key, alert.kind)
                    }
                }
                .onFailure { Timber.w(it, "event=charge_alert_failed key=%s", notification.key) }
        }
        // Forwarding keeps the source notification, so it replaces a dismissal.
        val effectiveDecision = if (
            forwardPlan != null && decision.action != ActionDirective.RE_NOTIFY
        ) {
            decision.copy(action = ActionDirective.FORWARD)
        } else {
            decision
        }
        val actionResult = runCatching {
            actionExecutor.execute(enrichedNotification, effectiveDecision)
        }.onFailure {
            Timber.w(
                it,
                "event=notification_action_failed package=%s key=%s requestedAction=%s",
                enrichedNotification.packageName,
                enrichedNotification.key,
                decision.action
            )
        }.getOrDefault(ActionDirective.KEEP)

        val processingDurationMillis = SystemClock.elapsedRealtime() - processingStartedElapsed
        val initialTrace = PluginAuditFormat.format(pipelineResult.traces)
        val auditId = database.auditLogDao().insert(
            AuditLogEntity(
                notificationKey = enrichedNotification.key,
                rawNotificationId = rawId,
                packageName = enrichedNotification.packageName,
                title = enrichedNotification.displayTitle(),
                text = enrichedNotification.displayContent(),
                pluginName = pipelineResult.winningPluginId,
                requestBody = buildObservationSummary(enrichedNotification),
                responseBody = decision.summary,
                verdict = decision.priority.name,
                requestedAction = decision.action.name,
                actionTaken = actionResult.name,
                observationStatus = enrichedNotification.observation.status.name,
                decisionSource = decision.source.name,
                confidence = decision.confidence,
                reason = decision.reason,
                fallbackReason = decision.fallbackReason,
                processingStartedAt = processingStartedAt,
                processingDurationMillis = processingDurationMillis,
                modelDurationMillis = decision.modelDurationMillis,
                forwardTargets = forwardPlan?.targets?.joinToString(",") { it.name },
                forwardStatus = forwardPlan?.let { ForwardStatus.PENDING.name },
                forwardDetail = forwardPlan?.let { ForwardAuditState.initial(it.targets) },
                pluginTrace = initialTrace,
                timestamp = enrichedNotification.postedAt
            )
        )

        // Stage 3: Parallel Post-Action Sink Plugins (isolated timeouts + egress gating)
        if (forwardPlan != null) {
            forwardSinkPlugin?.stagePlan(auditId, forwardPlan)
        }
        val sinkTraces = try {
            pluginOrchestrator.runPostActionSinks(
                PostActionContext(
                    notification = enrichedNotification,
                    decision = decision,
                    effectiveDecision = effectiveDecision,
                    auditId = auditId,
                    attributes = pipelineResult.attributes
                )
            )
        } finally {
            forwardSinkPlugin?.clearStagedPlan(auditId)
        }

        if (sinkTraces.isNotEmpty()) {
            val fullTrace = PluginAuditFormat.format(pipelineResult.traces + sinkTraces)
            runCatching {
                database.auditLogDao().updatePluginTrace(auditId, fullTrace)
            }.onFailure {
                Timber.w(it, "event=plugin_trace_update_failed auditId=%d", auditId)
            }
        }

        if (decision.modelDeferred) {
            val forwarded = forwardPlan != null
            val initialPriority = decision.priority
            deferredModelAnalyzer?.submit(
                DeferredModelRequest(auditId, enrichedNotification, rules)
            ) { late ->
                applyDeferredDecision(auditId, enrichedNotification, late, forwarded, initialPriority)
            }
        }

        Timber.i(
            "event=processing_completed package=%s key=%s rawId=%d auditId=%d observation=%s decision=%s source=%s plugin=%s action=%s durationMs=%d",
            enrichedNotification.packageName,
            enrichedNotification.key,
            rawId,
            auditId,
            enrichedNotification.observation.status,
            decision.priority,
            decision.source,
            pipelineResult.winningPluginId,
            actionResult,
            processingDurationMillis
        )
    }

    /**
     * Records the model verdict that arrived after the rule-based handling. A message
     * the rules did not forward is forwarded now if the verdict makes the rule match
     * (e.g. a minimum-priority condition); one already forwarded is left alone.
     */
    internal suspend fun applyDeferredDecision(
        auditId: Long,
        notification: NormalizedNotification,
        decision: NotificationDecision,
        alreadyForwarded: Boolean,
        initialPriority: Priority = Priority.NORMAL
    ) {
        database.auditLogDao().updateDecision(
            id = auditId,
            verdict = decision.priority.name,
            requestedAction = decision.action.name,
            decisionSource = decision.source.name,
            confidence = decision.confidence,
            reason = decision.reason,
            fallbackReason = decision.fallbackReason,
            summary = decision.summary,
            modelDurationMillis = decision.modelDurationMillis
        )
        if (initialPriority != Priority.HIGH && decision.priority == Priority.HIGH) {
            runCatching { onDeferredDecision?.invoke(notification, decision) }
                .onFailure { Timber.w(it, "event=deferred_decision_callback_failed key=%s", notification.key) }
        }
        if (alreadyForwarded || !isForwardSinkEnabled()) return
        val coordinator = forwardCoordinator ?: return
        val plan = runCatching { coordinator.plan(notification, decision) }
            .onFailure { Timber.w(it, "event=deferred_forward_plan_failed key=%s", notification.key) }
            .getOrNull() ?: return
        database.auditLogDao().updateForwardPlan(
            id = auditId,
            targets = plan.targets.joinToString(",") { it.name },
            status = ForwardStatus.PENDING.name,
            detail = ForwardAuditState.initial(plan.targets)
        )
        val duplicates = coordinator.enqueue(plan, auditId)
        val recorder = ForwardAuditRecorder(database)
        duplicates.forEach { target ->
            recorder.record(auditId, target, ForwardStatus.SKIPPED, ForwardSinkPlugin.DUPLICATE_REASON)
        }
        Timber.i(
            "event=deferred_forward_queued key=%s auditId=%d targets=%d",
            notification.key,
            auditId,
            plan.targets.size - duplicates.size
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
