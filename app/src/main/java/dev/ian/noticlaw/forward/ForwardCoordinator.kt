package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.message.ChargeSmsDetector
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import timber.log.Timber

/**
 * Decides whether a processed notification is forwarded and hands it to the
 * scheduler. Matching is independent of the AI decision, so it also works when
 * no model is available.
 */
class ForwardCoordinator(
    private val configProvider: () -> ForwardConfig,
    private val matcher: ForwardRuleMatcher,
    private val deduplicator: ForwardDeduplicator,
    private val scheduler: ForwardScheduler
) {
    /** Returns the forward to perform, or null. Consumes a dedupe slot when non-null. */
    fun plan(notification: NormalizedNotification, decision: NotificationDecision): ForwardPlan? {
        val config = configProvider()
        if (!config.egressAllowed) return null
        val policy = DataEgressPolicy(forwardAllowed = config.egressAllowed)
        if (!policy.isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.FORWARD,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        ) {
            return null
        }
        val base = ForwardMessage.from(notification)
        if (base.body.isBlank()) return null
        val charge = runCatching { ChargeSmsDetector.detect(base.body, base.sender, config.charge) }
            .onFailure { Timber.w(it, "event=charge_detection_failed key=%s", notification.key) }
            .getOrNull()
        val message = base.copy(charge = charge)
        val rule = config.rule
        val highPriority = charge != null && config.charge.forwardHighPriority
        val matched = if (highPriority) {
            matcher.matchesCharge(rule, message)
        } else {
            matcher.matches(rule, message, decision.priority)
        }
        if (!matched) return null
        val targets = rule.targets.filter(config::isConfigured).sortedBy { it.ordinal }
        if (targets.isEmpty()) return null
        if (!deduplicator.tryAcquire(notification.key, message.contentHash, message.body)) {
            Timber.d("event=forward_deduplicated key=%s", notification.key)
            return null
        }
        if (charge != null) {
            Timber.i(
                "event=charge_detected key=%s kind=%s highPriority=%s",
                notification.key,
                charge.kind,
                highPriority
            )
        }
        return ForwardPlan(
            message = message,
            targets = targets,
            delayMillis = if (highPriority) 0L else rule.confirmDelayMillis,
            highPriority = highPriority
        )
    }

    /** Queues every target and returns the ones skipped as already queued or sent. */
    suspend fun enqueue(plan: ForwardPlan, auditId: Long): List<ForwardTargetType> =
        plan.targets.filterNot { target ->
            scheduler.enqueue(plan.message, target, auditId, plan.delayMillis, plan.highPriority)
        }
}
