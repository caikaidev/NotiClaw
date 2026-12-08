package dev.ian.noticlaw.ai.remote

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * User supplied configuration for an OpenAI-compatible chat completions endpoint.
 * Only honored by distributions compiled with REMOTE_AI_ENABLED (the dev build).
 */
data class RemoteAiConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val apiKey: String = "",
    val model: String = ""
) {
    val isUsable: Boolean
        get() = enabled &&
            baseUrl.isNotBlank() &&
            apiKey.isNotBlank() &&
            model.isNotBlank()

    /** Endpoint used for chat completions; accepts a base URL or a full endpoint URL. */
    val chatCompletionsUrl: String
        get() {
            val trimmed = baseUrl.trim().trimEnd('/')
            return if (trimmed.endsWith(CHAT_COMPLETIONS_SUFFIX)) {
                trimmed
            } else {
                trimmed + CHAT_COMPLETIONS_SUFFIX
            }
        }

    override fun toString(): String =
        "RemoteAiConfig(enabled=$enabled, baseUrl=$baseUrl, model=$model, apiKeyConfigured=${apiKey.isNotBlank()})"

    private companion object {
        const val CHAT_COMPLETIONS_SUFFIX = "/chat/completions"
    }
}

class RemoteAiConfigStore(
    context: Context,
    private val apiKeyProtector: ApiKeyProtector = KeystoreApiKeyProtector()
) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<RemoteAiConfig> = _config.asStateFlow()

    fun save(config: RemoteAiConfig) {
        preferences.edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putString(KEY_BASE_URL, config.baseUrl.trim())
            if (putEncryptedKey(config.apiKey.trim())) {
                // Only drop the plaintext entry once the encrypted copy exists.
                remove(KEY_API_KEY)
            }
            putString(KEY_MODEL, config.model.trim())
        }
        _config.value = loadConfig()
    }

    private fun loadConfig(): RemoteAiConfig = RemoteAiConfig(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        baseUrl = preferences.getString(KEY_BASE_URL, "").orEmpty(),
        apiKey = loadApiKey(),
        model = preferences.getString(KEY_MODEL, "").orEmpty()
    )

    private fun loadApiKey(): String {
        val encrypted = preferences.getString(KEY_API_KEY_ENCRYPTED, null)
        if (encrypted != null) {
            val revealed = apiKeyProtector.reveal(encrypted)
            if (revealed == null) {
                // Undecryptable (restored onto another device, invalidated key);
                // drop the blob so the user is asked to re-enter the key once
                // instead of failing on every read.
                preferences.edit { remove(KEY_API_KEY_ENCRYPTED) }
                return ""
            }
            return revealed
        }
        // One-time migration of keys stored in plaintext before encryption
        // existed. If the Keystore is unavailable the plaintext entry stays and
        // the migration is retried on the next load.
        val legacy = preferences.getString(KEY_API_KEY, null)
        if (!legacy.isNullOrBlank()) {
            val trimmed = legacy.trim()
            val blob = runCatching { apiKeyProtector.protect(trimmed) }
                .getOrElse { failure ->
                    Timber.w(failure, "event=api_key_migration_failed")
                    null
                }
                ?: return ""
            preferences.edit {
                putString(KEY_API_KEY_ENCRYPTED, blob)
                remove(KEY_API_KEY)
            }
            Timber.i("event=api_key_migrated_to_encrypted_storage")
            return trimmed
        }
        return ""
    }

    /**
     * Writes the encrypted form of [plainKey]; returns false without touching
     * existing entries when encryption is unavailable.
     */
    private fun android.content.SharedPreferences.Editor.putEncryptedKey(
        plainKey: String
    ): Boolean {
        if (plainKey.isBlank()) {
            remove(KEY_API_KEY_ENCRYPTED)
            return true
        }
        val blob = runCatching { apiKeyProtector.protect(plainKey) }
            .getOrElse { failure ->
                Timber.w(failure, "event=api_key_encrypt_failed")
                return false
            }
        putString(KEY_API_KEY_ENCRYPTED, blob)
        return true
    }

    private companion object {
        const val PREFERENCES_NAME = "remote_ai_config"
        const val KEY_ENABLED = "enabled"
        const val KEY_BASE_URL = "base_url"
        const val KEY_API_KEY = "api_key"
        const val KEY_API_KEY_ENCRYPTED = "api_key_encrypted"
        const val KEY_MODEL = "model"
    }
}
