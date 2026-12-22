package dev.ian.noticlaw.ai.remote

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Configuration for the Cloudflare Workers AI relay (`https://gemini.kaiye.im/generate`),
 * matching QuillKey's relay protocol (`x-relay-token`, `prompt`, `model`, `maxTokens`).
 *
 * Cloud rewriting is strictly an optional enhancement on redacted text; when disabled or
 * unconfigured, learning broadcast operates completely locally without blocking playback.
 */
data class CloudflareRelayConfig(
    val enabled: Boolean = false,
    val endpoint: String = DEFAULT_ENDPOINT,
    val model: String = DEFAULT_MODEL,
    val relayToken: String = ""
) {
    val normalizedEndpoint: String
        get() = endpoint.trim().ifEmpty { DEFAULT_ENDPOINT }

    val normalizedModel: String
        get() = model.trim().ifEmpty { DEFAULT_MODEL }

    val hasValidEndpoint: Boolean
        get() = isAllowedRelayEndpoint(normalizedEndpoint)

    val isUsable: Boolean
        get() = enabled &&
            hasValidEndpoint &&
            relayToken.isNotBlank() &&
            normalizedModel.isNotBlank()

    override fun toString(): String =
        "CloudflareRelayConfig(enabled=$enabled, endpoint=$normalizedEndpoint, model=$normalizedModel, tokenConfigured=${relayToken.isNotBlank()})"

    companion object {
        const val DEFAULT_ENDPOINT = "https://gemini.kaiye.im/generate"
        const val DEFAULT_MODEL = "@cf/zai-org/glm-4.7-flash"

        fun isAllowedRelayEndpoint(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://127.0.0.1", ignoreCase = true) ||
                trimmed.startsWith("http://localhost", ignoreCase = true)
        }
    }
}

/**
 * Persists Cloudflare relay settings locally with the relay token encrypted via
 * Android Keystore AES/GCM ([ApiKeyProtector]). Excluded from Android backups.
 */
class CloudflareRelayConfigStore(
    context: Context,
    private val apiKeyProtector: ApiKeyProtector = KeystoreApiKeyProtector()
) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )
    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<CloudflareRelayConfig> = _config.asStateFlow()

    fun save(config: CloudflareRelayConfig): Boolean {
        val trimmedToken = config.relayToken.trim()
        val encrypted = if (trimmedToken.isEmpty()) {
            ""
        } else {
            runCatching { apiKeyProtector.protect(trimmedToken) }
                .onFailure { Timber.w(it, "event=cf_relay_token_encrypt_failed") }
                .getOrNull() ?: return false
        }
        preferences.edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putString(KEY_ENDPOINT, config.endpoint.trim().ifEmpty { CloudflareRelayConfig.DEFAULT_ENDPOINT })
            putString(KEY_MODEL, config.model.trim().ifEmpty { CloudflareRelayConfig.DEFAULT_MODEL })
            if (encrypted.isEmpty()) {
                remove(KEY_TOKEN_ENCRYPTED)
            } else {
                putString(KEY_TOKEN_ENCRYPTED, encrypted)
            }
        }
        _config.value = loadConfig()
        return true
    }

    private fun loadConfig(): CloudflareRelayConfig = CloudflareRelayConfig(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        endpoint = preferences.getString(KEY_ENDPOINT, CloudflareRelayConfig.DEFAULT_ENDPOINT)
            .orEmpty()
            .ifBlank { CloudflareRelayConfig.DEFAULT_ENDPOINT },
        model = preferences.getString(KEY_MODEL, CloudflareRelayConfig.DEFAULT_MODEL)
            .orEmpty()
            .ifBlank { CloudflareRelayConfig.DEFAULT_MODEL },
        relayToken = loadToken()
    )

    private fun loadToken(): String {
        val encrypted = preferences.getString(KEY_TOKEN_ENCRYPTED, null) ?: return ""
        val revealed = apiKeyProtector.reveal(encrypted)
        if (revealed == null) {
            preferences.edit { remove(KEY_TOKEN_ENCRYPTED) }
            return ""
        }
        return revealed
    }

    companion object {
        const val PREFERENCES_NAME = "ear_cloud_relay_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_MODEL = "model"
        private const val KEY_TOKEN_ENCRYPTED = "relay_token_encrypted"
    }
}
