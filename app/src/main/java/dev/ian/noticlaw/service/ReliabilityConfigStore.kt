package dev.ian.noticlaw.service

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ReliabilityConfig(
    /** Runs [KeepAliveService] with an ongoing notification so OEM killers spare the process. */
    val keepAliveEnabled: Boolean = false,
    /** OEM settings the user confirmed by hand; the system offers no API to read them. */
    val acknowledgedOemSettings: Set<String> = emptySet()
)

class ReliabilityConfigStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<ReliabilityConfig> = _config.asStateFlow()

    fun setKeepAlive(enabled: Boolean) = update { it.copy(keepAliveEnabled = enabled) }

    fun setAcknowledged(id: String, acknowledged: Boolean) = update {
        it.copy(
            acknowledgedOemSettings = if (acknowledged) {
                it.acknowledgedOemSettings + id
            } else {
                it.acknowledgedOemSettings - id
            }
        )
    }

    private fun update(transform: (ReliabilityConfig) -> ReliabilityConfig) {
        val updated = transform(_config.value)
        preferences.edit {
            putBoolean(KEY_KEEP_ALIVE, updated.keepAliveEnabled)
            putStringSet(KEY_ACKNOWLEDGED, updated.acknowledgedOemSettings)
        }
        _config.value = updated
    }

    private fun load() = ReliabilityConfig(
        keepAliveEnabled = preferences.getBoolean(KEY_KEEP_ALIVE, false),
        acknowledgedOemSettings = preferences.getStringSet(KEY_ACKNOWLEDGED, null).orEmpty().toSet()
    )

    private companion object {
        const val PREFERENCES_NAME = "reliability_config"
        const val KEY_KEEP_ALIVE = "keep_alive_enabled"
        const val KEY_ACKNOWLEDGED = "acknowledged_oem_settings"
    }
}
