package dev.ian.noticlaw.domain.plugin

import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedNotification

data class DecisionProposal(
    val pluginId: String,
    val priorityOrder: Int,
    val decision: NotificationDecision
)

data class ResolvedPluginDecision(
    val decision: NotificationDecision,
    val winningPluginId: String
)

/**
 * Resolves multiple decision plugin proposals deterministically with safety-first
 * fail-open precedence:
 * - RE_NOTIFY > FORWARD > KEEP > DISMISS
 * - HIGH > NORMAL > LOW
 * - Never allows DISMISS when notification eligibility forbids auto-dismissal.
 */
class PluginConflictResolver {
    fun resolve(
        notification: NormalizedNotification,
        proposals: List<DecisionProposal>,
        fallbackReason: String = "No decision plugin matched; kept by fail-open policy."
    ): ResolvedPluginDecision {
        if (proposals.isEmpty()) {
            return ResolvedPluginDecision(
                decision = NotificationDecision(
                    priority = Priority.NORMAL,
                    summary = null,
                    confidence = 1f,
                    reason = "Kept by fail-open policy.",
                    source = DecisionSource.DEFAULT,
                    action = ActionDirective.KEEP,
                    fallbackReason = fallbackReason
                ),
                winningPluginId = DEFAULT_PLUGIN_ID
            )
        }

        val sanitized = proposals.map { proposal ->
            proposal.copy(decision = enforceSafetyBoundary(notification, proposal.decision))
        }
        if (sanitized.size == 1) {
            val single = sanitized.first()
            return ResolvedPluginDecision(
                decision = single.decision,
                winningPluginId = single.pluginId
            )
        }

        val winner = sanitized.minWith(
            compareBy<DecisionProposal>(
                { actionSafetyRank(it.decision.action) },
                { priorityRank(it.decision.priority) },
                { -it.decision.confidence },
                { it.priorityOrder },
                { it.pluginId }
            )
        )

        val mergedSummary = winner.decision.summary
            ?: sanitized.firstNotNullOfOrNull { it.decision.summary }
        val mergedModelDuration = winner.decision.modelDurationMillis
            ?: sanitized.firstNotNullOfOrNull { it.decision.modelDurationMillis }

        return ResolvedPluginDecision(
            decision = winner.decision.copy(
                summary = mergedSummary,
                modelDurationMillis = mergedModelDuration
            ),
            winningPluginId = winner.pluginId
        )
    }

    private fun enforceSafetyBoundary(
        notification: NormalizedNotification,
        decision: NotificationDecision
    ): NotificationDecision {
        if (decision.action == ActionDirective.DISMISS && !notification.eligibility.mayAutoDismiss) {
            return decision.copy(
                action = ActionDirective.KEEP,
                fallbackReason = decision.fallbackReason
                    ?: "Auto-dismiss blocked by fail-open observation policy."
            )
        }
        return decision
    }

    private fun actionSafetyRank(action: ActionDirective): Int = when (action) {
        ActionDirective.RE_NOTIFY -> 0
        ActionDirective.FORWARD -> 1
        ActionDirective.KEEP -> 2
        ActionDirective.DISMISS -> 3
    }

    private fun priorityRank(priority: Priority): Int = when (priority) {
        Priority.HIGH -> 0
        Priority.NORMAL -> 1
        Priority.LOW -> 2
    }

    companion object {
        const val DEFAULT_PLUGIN_ID = "default_fail_open"
    }
}
