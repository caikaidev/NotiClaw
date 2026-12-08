package dev.ian.noticlaw.domain.plugin

object PluginAuditFormat {
    fun format(traces: List<PluginTraceEntry>): String? {
        if (traces.isEmpty()) return null
        val grouped = PluginStage.entries.mapNotNull { stage ->
            val items = traces.filter { it.stage == stage }
            if (items.isEmpty()) {
                null
            } else {
                val modeTag = if (stage == PluginStage.POST_ACTION) "PARALLEL" else "SERIAL"
                val entries = items.joinToString(", ") { entry ->
                    "${entry.pluginId}=${entry.status.name}(${entry.durationMillis}ms)"
                }
                "${stage.name}[$modeTag]: $entries"
            }
        }
        return grouped.joinToString(" | ").ifBlank { null }
    }
}
