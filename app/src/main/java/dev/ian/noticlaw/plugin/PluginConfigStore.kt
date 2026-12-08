package dev.ian.noticlaw.plugin

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.plugin.PluginRuntimeConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Persists user-configured plugin enable/disable overrides and priority overrides locally.
 * Contains no secrets or notification content.
 */
class PluginConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    private val _config = MutableStateFlow(load())
    val config: StateFlow<PluginRuntimeConfig> = _config.asStateFlow()

    fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        val current = _config.value
        val updated = current.copy(
            enabledOverrides = current.enabledOverrides + (pluginId to enabled)
        )
        save(updated)
    }

    fun setPluginPriorities(overrides: Map<String, Int>) {
        val current = _config.value
        val updated = current.copy(
            priorityOverrides = current.priorityOverrides + overrides
        )
        save(updated)
    }

    fun resetDefaults() {
        save(PluginRuntimeConfig())
    }

    private fun save(config: PluginRuntimeConfig) {
        val enabledJson = JSONObject().apply {
            config.enabledOverrides.forEach { (id, enabled) -> put(id, enabled) }
        }
        val priorityJson = JSONObject().apply {
            config.priorityOverrides.forEach { (id, priority) -> put(id, priority) }
        }
        prefs.edit {
            putString(KEY_ENABLED_OVERRIDES, enabledJson.toString())
            putString(KEY_PRIORITY_OVERRIDES, priorityJson.toString())
        }
        _config.value = config
    }

    private fun load(): PluginRuntimeConfig {
        val enabledMap = parseBooleanMap(prefs.getString(KEY_ENABLED_OVERRIDES, null))
        val priorityMap = parseIntMap(prefs.getString(KEY_PRIORITY_OVERRIDES, null))
        return PluginRuntimeConfig(
            enabledOverrides = enabledMap,
            priorityOverrides = priorityMap
        )
    }

    private fun parseBooleanMap(raw: String?): Map<String, Boolean> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, json.optBoolean(key))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun parseIntMap(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, json.optInt(key))
                }
            }
        }.getOrDefault(emptyMap())
    }

    companion object {
        const val PREFS_NAME = "plugin_config"
        private const val KEY_ENABLED_OVERRIDES = "enabled_overrides"
        private const val KEY_PRIORITY_OVERRIDES = "priority_overrides"
    }
}
