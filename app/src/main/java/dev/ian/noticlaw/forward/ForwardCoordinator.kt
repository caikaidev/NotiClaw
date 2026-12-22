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
 *
 * SMS, whether seen by broadcast or as a messaging-app notification, is one source
 * governed by [ForwardConfig.smsEnabled] and is not limited by [ForwardRule.packages].
 */
class ForwardCoordinator(
    private val configProvider: () -> ForwardConfig,
    private val matcher: ForwardRuleMatcher,
    private val deduplicator: ForwardDeduplicator,
    private val scheduler: ForwardScheduler,
    private val isSmsSource: (String) -> Boolean = { SmsSources.isSmsSource(it) }
) {
    /** Returns the forward to perform, or null. Consumes a dedupe slot when non-null. */
    fun plan(notification: NormalizedNotification, decision: NotificationDecision): ForwardPlan? {
        val config = configProvider()
        val sms = isSmsSource(notification.packageName)
        fun reject(reason: ForwardRejection, highPriority: Boolean = false): ForwardPlan? {
            Timber.i(
                "event=forward_plan_rejected reason=%s package=%s key=%s sms=%s priority=%s highPriority=%s",
                reason.code,
                notification.packageName,
                notification.key,
                sms,
                decision.priority,
                highPriority
            )
            return null
        }

        if (!config.egressAllowed) return reject(ForwardRejection.FORWARDING_OFF)
        val policy = DataEgressPolicy(forwardAllowed = config.egressAllowed)
        if (!policy.isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.FORWARD,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        ) {
            return reject(ForwardRejection.FORWARDING_OFF)
        }
        if (sms && !config.smsEnabled) return reject(ForwardRejection.SMS_SOURCE_OFF)
        val base = ForwardMessage.from(notification)
        if (base.body.isBlank()) return reject(ForwardRejection.EMPTY_BODY)
        val charge = runCatching { ChargeSmsDetector.detect(base.body, base.sender, config.charge) }
            .onFailure { Timber.w(it, "event=charge_detection_failed key=%s", notification.key) }
            .getOrNull()
        val message = base.copy(charge = charge)
        val rule = config.rule
        val highPriority = charge != null && config.charge.forwardHighPriority
        val rejection = if (highPriority) {
            matcher.evaluateCharge(rule, message, packageFilterApplies = !sms)
        } else {
            matcher.evaluate(rule, message, decision.priority, packageFilterApplies = !sms)
        }
        if (rejection != null) return reject(rejection, highPriority)
        val targets = rule.targets.filter(config::isConfigured).sortedBy { it.ordinal }
        if (targets.isEmpty()) return reject(ForwardRejection.TARGETS_NOT_CONFIGURED, highPriority)
        if (!deduplicator.tryAcquire(notification.key, message.contentHash, message.body)) {
            return reject(ForwardRejection.DUPLICATE, highPriority)
        }
        if (charge != null) {
            Timber.i(
                "event=charge_detected key=%s kind=%s highPriority=%s",
                notification.key,
                charge.kind,
                highPriority
            )
        }
        Timber.i(
            "event=forward_planned package=%s key=%s sms=%s targets=%s highPriority=%s",
            notification.packageName,
            notification.key,
            sms,
            targets.joinToString(",") { it.name },
            highPriority
        )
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
