package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.analyzer.NotificationDecision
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
        val message = ForwardMessage.from(notification)
        if (message.body.isBlank()) return null
        val rule = config.rule
        if (!matcher.matches(rule, message, decision.priority)) return null
        val targets = rule.targets.filter(config::isConfigured).sortedBy { it.ordinal }
        if (targets.isEmpty()) return null
        if (!deduplicator.tryAcquire(notification.key, message.contentHash)) {
            Timber.d("event=forward_deduplicated key=%s", notification.key)
            return null
        }
        return ForwardPlan(message, targets, rule.confirmDelayMillis)
    }

    fun enqueue(plan: ForwardPlan, auditId: Long) {
        plan.targets.forEach { target ->
            scheduler.enqueue(plan.message, target, auditId, plan.delayMillis)
        }
    }
}
