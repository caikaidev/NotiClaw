package dev.ian.noticlaw.plugin

import dev.ian.noticlaw.corpus.CorpusRepository
import dev.ian.noticlaw.corpus.MessageSampleRepository
import dev.ian.noticlaw.data.local.NotiClawDatabase
import dev.ian.noticlaw.domain.plugin.ActionSinkPlugin
import dev.ian.noticlaw.domain.plugin.PluginExecutionMode
import dev.ian.noticlaw.domain.plugin.PluginMetadata
import dev.ian.noticlaw.domain.plugin.PluginStage
import dev.ian.noticlaw.domain.plugin.PostActionContext
import dev.ian.noticlaw.domain.plugin.SinkOutcome
import dev.ian.noticlaw.forward.ForwardAuditRecorder
import dev.ian.noticlaw.forward.ForwardAuditState
import dev.ian.noticlaw.forward.ForwardCoordinator
import dev.ian.noticlaw.forward.ForwardPlan
import dev.ian.noticlaw.forward.ForwardStatus
import dev.ian.noticlaw.privacy.DataEgressTarget
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * Parallel post-action sink plugin that enqueues planned conditional forwards
 * (Bark, Webhook, Telegram) through [ForwardCoordinator] and records enqueue failures.
 */
class ForwardSinkPlugin(
    private val forwardCoordinator: ForwardCoordinator,
    private val database: NotiClawDatabase
) : ActionSinkPlugin {
    private val pendingPlans = ConcurrentHashMap<Long, ForwardPlan>()

    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "Conditional Forwarding",
        description = "Enqueues matched notifications to configured Bark, Webhook, or Telegram targets.",
        stage = PluginStage.POST_ACTION,
        executionMode = PluginExecutionMode.PARALLEL,
        priority = 10,
        timeoutMillis = PluginMetadata.SINK_TIMEOUT_MILLIS,
        egressTarget = DataEgressTarget.FORWARD,
        canDisable = true,
        defaultEnabled = true
    )

    fun stagePlan(auditId: Long, plan: ForwardPlan) {
        pendingPlans[auditId] = plan
    }

    fun clearStagedPlan(auditId: Long) {
        pendingPlans.remove(auditId)
    }

    override suspend fun execute(context: PostActionContext): SinkOutcome {
        val plan = pendingPlans.remove(context.auditId)
            ?: return SinkOutcome(detail = "No matching forward plan", applied = false)
        return try {
            val duplicates = forwardCoordinator.enqueue(plan, context.auditId)
            val recorder = ForwardAuditRecorder(database)
            duplicates.forEach { target ->
                recorder.record(context.auditId, target, ForwardStatus.SKIPPED, DUPLICATE_REASON)
            }
            SinkOutcome(
                detail = "Queued ${plan.targets.size - duplicates.size} target(s)" +
                    if (duplicates.isEmpty()) "" else ", ${duplicates.size} duplicate(s) skipped",
                applied = duplicates.size < plan.targets.size
            )
        } catch (failure: Exception) {
            Timber.w(failure, "event=forward_enqueue_failed key=%s", context.notification.key)
            database.auditLogDao().updateForward(
                id = context.auditId,
                status = ForwardStatus.FAILED.name,
                detail = plan.targets.fold(null as String?) { detail, target ->
                    ForwardAuditState.update(
                        detail,
                        target,
                        ForwardStatus.FAILED,
                        "enqueue failed"
                    )
                }
            )
            throw failure
        }
    }

    companion object {
        const val PLUGIN_ID = "forward_sink"
        const val DUPLICATE_REASON = "duplicate"
    }
}

/**
 * Parallel post-action sink plugin that feeds monitored notifications into the local
 * VocalLab Chinese corpus repository without blocking notification handling.
 */
class CorpusCollectorSinkPlugin(
    private val corpusRepository: CorpusRepository,
    private val messageSampleRepository: MessageSampleRepository? = null
) : ActionSinkPlugin {
    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "Corpus Collector",
        description = "Collects eligible Chinese notification snippets locally for VocalLab export.",
        stage = PluginStage.POST_ACTION,
        executionMode = PluginExecutionMode.PARALLEL,
        priority = 20,
        timeoutMillis = PluginMetadata.SINK_TIMEOUT_MILLIS,
        egressTarget = null,
        canDisable = true,
        defaultEnabled = true
    )

    override suspend fun execute(context: PostActionContext): SinkOutcome {
        corpusRepository.collectFromNotification(
            notification = context.notification,
            isMonitoredApp = true
        )
        messageSampleRepository?.collect(context.notification)
        return SinkOutcome(detail = "Collected locally", applied = true)
    }

    companion object {
        const val PLUGIN_ID = "corpus_sink"
    }
}
