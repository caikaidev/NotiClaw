package dev.ian.noticlaw.plugin

import dev.ian.noticlaw.domain.plugin.ActionSinkPlugin
import dev.ian.noticlaw.domain.plugin.DecisionPlugin
import dev.ian.noticlaw.domain.plugin.EnricherPlugin
import dev.ian.noticlaw.domain.plugin.NotificationPlugin
import dev.ian.noticlaw.domain.plugin.PluginExecutionMode
import dev.ian.noticlaw.domain.plugin.PluginMetadata
import dev.ian.noticlaw.domain.plugin.PluginRuntimeConfig
import dev.ian.noticlaw.domain.plugin.PluginStage
import dev.ian.noticlaw.privacy.DataEgressTarget
import java.util.concurrent.CopyOnWriteArrayList

data class PluginDescriptor(
    val id: String,
    val displayName: String,
    val description: String,
    val stage: PluginStage,
    val executionMode: PluginExecutionMode,
    val effectivePriority: Int,
    val defaultPriority: Int,
    val timeoutMillis: Long,
    val egressTarget: DataEgressTarget?,
    val canDisable: Boolean,
    val enabled: Boolean
)

/**
 * Thread-safe in-process registry for notification plugins.
 * Supports registering built-in or additional Kotlin plugins without dynamic code loading.
 */
class PluginRegistry(
    initialPlugins: List<NotificationPlugin> = emptyList()
) {
    private val plugins = CopyOnWriteArrayList<NotificationPlugin>(initialPlugins)

    fun register(plugin: NotificationPlugin) {
        plugins.removeAll { it.metadata.id == plugin.metadata.id }
        plugins.add(plugin)
    }

    fun unregister(pluginId: String) {
        plugins.removeAll { it.metadata.id == pluginId }
    }

    fun allPlugins(): List<NotificationPlugin> = plugins.toList()

    fun enrichers(): List<EnricherPlugin> = plugins.filterIsInstance<EnricherPlugin>()

    fun decisionPlugins(): List<DecisionPlugin> = plugins.filterIsInstance<DecisionPlugin>()

    fun sinkPlugins(): List<ActionSinkPlugin> = plugins.filterIsInstance<ActionSinkPlugin>()

    fun isPluginEnabled(pluginId: String, config: PluginRuntimeConfig): Boolean {
        val meta = plugins.firstOrNull { it.metadata.id == pluginId }?.metadata ?: return false
        return config.isEnabled(meta)
    }

    fun descriptors(config: PluginRuntimeConfig): List<PluginDescriptor> =
        plugins
            .map { it.metadata }
            .sortedWith(
                compareBy<PluginMetadata>(
                    { it.stage.ordinal },
                    { config.effectivePriority(it) },
                    { it.id }
                )
            )
            .map { meta ->
                PluginDescriptor(
                    id = meta.id,
                    displayName = meta.displayName,
                    description = meta.description,
                    stage = meta.stage,
                    executionMode = meta.executionMode,
                    effectivePriority = config.effectivePriority(meta),
                    defaultPriority = meta.priority,
                    timeoutMillis = meta.timeoutMillis,
                    egressTarget = meta.egressTarget,
                    canDisable = meta.canDisable,
                    enabled = config.isEnabled(meta)
                )
            }

    /**
     * Swaps the effective priority of [pluginId] with its adjacent sibling within the same stage.
     * Returns the updated priority map for all plugins in that stage, or null if no move is possible.
     */
    fun computeStageReorder(
        pluginId: String,
        moveUp: Boolean,
        config: PluginRuntimeConfig
    ): Map<String, Int>? {
        val target = plugins.firstOrNull { it.metadata.id == pluginId }?.metadata ?: return null
        val siblings = plugins
            .map { it.metadata }
            .filter { it.stage == target.stage }
            .sortedWith(compareBy({ config.effectivePriority(it) }, { it.id }))
            .toMutableList()
        val index = siblings.indexOfFirst { it.id == pluginId }
        if (index < 0) return null
        val swapIndex = if (moveUp) index - 1 else index + 1
        if (swapIndex !in siblings.indices) return null

        val item = siblings.removeAt(index)
        siblings.add(swapIndex, item)
        return siblings.mapIndexed { idx, meta -> meta.id to (idx + 1) * 10 }.toMap()
    }
}
