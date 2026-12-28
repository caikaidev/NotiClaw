package dev.ian.noticlaw.plugin

import dev.ian.noticlaw.domain.plugin.ActionSinkPlugin
import dev.ian.noticlaw.domain.plugin.PluginExecutionMode
import dev.ian.noticlaw.domain.plugin.PluginMetadata
import dev.ian.noticlaw.domain.plugin.PluginStage
import dev.ian.noticlaw.domain.plugin.PostActionContext
import dev.ian.noticlaw.domain.plugin.SinkOutcome
import dev.ian.noticlaw.ear.EarBriefingCoordinator
import dev.ian.noticlaw.ear.EarSubmitResult

/**
 * Independent parallel post-action sink plugin for headphone English briefings.
 * Off by default; submits eligible notifications asynchronously in < 20ms without
 * blocking the notification pipeline.
 */
class EarBriefingSinkPlugin(
    private val coordinator: EarBriefingCoordinator
) : ActionSinkPlugin {

    override val metadata: PluginMetadata = PluginMetadata(
        id = PLUGIN_ID,
        displayName = "Ear Briefing (Headphones)",
        description = "Speaks concise English briefings through wired or trusted Bluetooth headphones when the screen is off and no audio/video is playing.",
        stage = PluginStage.POST_ACTION,
        executionMode = PluginExecutionMode.PARALLEL,
        priority = 30,
        timeoutMillis = PluginMetadata.SINK_TIMEOUT_MILLIS,
        egressTarget = null,
        canDisable = true,
        defaultEnabled = false
    )

    override suspend fun execute(context: PostActionContext): SinkOutcome {
        return when (val result = coordinator.submit(context.notification, context.decision)) {
            EarSubmitResult.Queued -> SinkOutcome(detail = "Queued for ear briefing", applied = true)
            EarSubmitResult.CoalescedBurst -> SinkOutcome(detail = "Coalesced burst summary", applied = true)
            is EarSubmitResult.Skipped -> SinkOutcome(detail = "Skipped (${result.reason})", applied = false)
        }
    }

    companion object {
        const val PLUGIN_ID = "ear_briefing_sink"
    }
}
