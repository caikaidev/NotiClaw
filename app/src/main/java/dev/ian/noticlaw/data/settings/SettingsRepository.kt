package dev.ian.noticlaw.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "noticlaw_settings")

class SettingsRepository(private val context: Context) {

    // ── Keys ────────────────────────────────────────────────
    private object Keys {
        val API_KEY = stringPreferencesKey("api_key")
        val BASE_URL = stringPreferencesKey("base_url")
        val MODEL = stringPreferencesKey("model")
        fun pluginEnabled(pluginId: String) = booleanPreferencesKey("plugin_enabled_$pluginId")
    }

    // ── API Key ─────────────────────────────────────────────
    val apiKey: Flow<String> = context.dataStore.data.map { it[Keys.API_KEY] ?: "" }

    suspend fun saveApiKey(value: String) {
        context.dataStore.edit { it[Keys.API_KEY] = value }
    }

    // ── Base URL ────────────────────────────────────────────
    val baseUrl: Flow<String> = context.dataStore.data.map { it[Keys.BASE_URL] ?: "https://api.openai.com/" }

    suspend fun saveBaseUrl(value: String) {
        context.dataStore.edit { it[Keys.BASE_URL] = value }
    }

    // ── Model ───────────────────────────────────────────────
    val model: Flow<String> = context.dataStore.data.map { it[Keys.MODEL] ?: "gpt-4o-mini" }

    suspend fun saveModel(value: String) {
        context.dataStore.edit { it[Keys.MODEL] = value }
    }

    // ── Plugin Enabled ──────────────────────────────────────
    fun pluginEnabled(pluginId: String): Flow<Boolean> {
        return context.dataStore.data.map { it[Keys.pluginEnabled(pluginId)] ?: false }
    }

    suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) {
        context.dataStore.edit { it[Keys.pluginEnabled(pluginId)] = enabled }
    }

    companion object {
        @Volatile
        private var INSTANCE: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SettingsRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
