package dev.ian.noticlaw.forward

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.ian.noticlaw.ai.remote.ApiKeyProtector
import dev.ian.noticlaw.ai.remote.KeystoreApiKeyProtector
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.message.ChargeRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

/**
 * Persists forwarding settings. The Bark device key, webhook URL and Telegram
 * bot token are encrypted with [ApiKeyProtector]; there is no plaintext fallback.
 */
class ForwardConfigStore(
    context: Context,
    private val protector: ApiKeyProtector = KeystoreApiKeyProtector()
) {
    private val preferences =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<ForwardConfig> = _config.asStateFlow()

    /** Returns false when a secret could not be encrypted; nothing is written then. */
    fun save(config: ForwardConfig): Boolean {
        val barkKey = encrypt(config.bark.deviceKey.trim()) ?: return false
        val webhookUrl = encrypt(config.webhook.url.trim()) ?: return false
        val telegramToken = encrypt(config.telegram.botToken.trim()) ?: return false
        preferences.edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putBoolean(KEY_ACKNOWLEDGED, config.riskAcknowledged)
            putStringSet(KEY_RULE_PACKAGES, config.rule.packages)
            putString(KEY_RULE_SENDER, config.rule.senderPattern)
            putString(KEY_RULE_KEYWORD, config.rule.keywordPattern)
            putStringSet(KEY_RULE_PRESETS, config.rule.presets.map { it.name }.toSet())
            putBoolean(KEY_RULE_ONLY_LOCKED, config.rule.onlyWhenLockedOrScreenOff)
            putInt(KEY_RULE_CONFIRM_DELAY, config.rule.confirmDelaySeconds)
            putInt(KEY_RULE_MIN_AWAY, config.rule.minAwayMinutes)
            putString(KEY_RULE_MIN_PRIORITY, config.rule.minPriority?.name)
            putStringSet(KEY_RULE_TARGETS, config.rule.targets.map { it.name }.toSet())
            putString(KEY_BARK_SERVER, config.bark.serverUrl.trim())
            putString(KEY_BARK_KEY, barkKey)
            putString(KEY_WEBHOOK_URL, webhookUrl)
            putString(KEY_TELEGRAM_TOKEN, telegramToken)
            putString(KEY_TELEGRAM_CHAT, config.telegram.chatId.trim())
            putBoolean(KEY_CHARGE_ENABLED, config.charge.enabled)
            putBoolean(KEY_CHARGE_HIGH_PRIORITY, config.charge.forwardHighPriority)
            putBoolean(KEY_CHARGE_LOCAL_ALERT, config.charge.localAlert)
            putString(KEY_CHARGE_KEYWORDS, config.charge.keywords.joinToString(LIST_SEPARATOR))
            putString(KEY_CHARGE_EXCLUDES, config.charge.excludeKeywords.joinToString(LIST_SEPARATOR))
            putString(KEY_CHARGE_MERCHANTS, config.charge.merchants.joinToString(LIST_SEPARATOR))
            putBoolean(KEY_SMS_ENABLED, config.smsEnabled)
        }
        _config.value = load()
        return true
    }

    private fun load(): ForwardConfig = ForwardConfig(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        riskAcknowledged = preferences.getBoolean(KEY_ACKNOWLEDGED, false),
        rule = ForwardRule(
            packages = preferences.getStringSet(KEY_RULE_PACKAGES, null).orEmpty(),
            senderPattern = preferences.getString(KEY_RULE_SENDER, "").orEmpty(),
            keywordPattern = preferences.getString(KEY_RULE_KEYWORD, "").orEmpty(),
            presets = preferences.getStringSet(KEY_RULE_PRESETS, null).orEmpty()
                .mapNotNull { name -> runCatching { ForwardPreset.valueOf(name) }.getOrNull() }
                .toSet(),
            onlyWhenLockedOrScreenOff = preferences.getBoolean(KEY_RULE_ONLY_LOCKED, false),
            confirmDelaySeconds = preferences.getInt(
                KEY_RULE_CONFIRM_DELAY,
                DEFAULT_CONFIRM_DELAY_SECONDS
            ),
            minAwayMinutes = preferences.getInt(KEY_RULE_MIN_AWAY, 0),
            minPriority = preferences.getString(KEY_RULE_MIN_PRIORITY, null)
                ?.let { name -> runCatching { Priority.valueOf(name) }.getOrNull() },
            targets = preferences.getStringSet(KEY_RULE_TARGETS, null).orEmpty()
                .mapNotNull { name -> runCatching { ForwardTargetType.valueOf(name) }.getOrNull() }
                .toSet()
        ),
        bark = BarkConfig(
            serverUrl = preferences.getString(KEY_BARK_SERVER, null)
                ?: BarkConfig.DEFAULT_SERVER_URL,
            deviceKey = decrypt(KEY_BARK_KEY)
        ),
        webhook = WebhookConfig(url = decrypt(KEY_WEBHOOK_URL)),
        telegram = TelegramConfig(
            botToken = decrypt(KEY_TELEGRAM_TOKEN),
            chatId = preferences.getString(KEY_TELEGRAM_CHAT, "").orEmpty()
        ),
        charge = ChargeRules(
            enabled = preferences.getBoolean(KEY_CHARGE_ENABLED, true),
            forwardHighPriority = preferences.getBoolean(KEY_CHARGE_HIGH_PRIORITY, true),
            localAlert = preferences.getBoolean(KEY_CHARGE_LOCAL_ALERT, true),
            keywords = loadList(KEY_CHARGE_KEYWORDS, ChargeRules.DEFAULT_KEYWORDS),
            excludeKeywords = loadList(KEY_CHARGE_EXCLUDES, ChargeRules.DEFAULT_EXCLUDE_KEYWORDS),
            merchants = loadList(KEY_CHARGE_MERCHANTS, ChargeRules.DEFAULT_MERCHANTS)
        ),
        smsEnabled = preferences.getBoolean(KEY_SMS_ENABLED, true)
    )

    /** A missing key means "never edited", so defaults apply; an empty string is a cleared list. */
    private fun loadList(key: String, defaults: List<String>): List<String> {
        val raw = preferences.getString(key, null) ?: return defaults
        return raw.split(LIST_SEPARATOR).map(String::trim).filter(String::isNotEmpty)
    }

    /** Blank input is stored as an empty marker so clearing a secret works. */
    private fun encrypt(plain: String): String? {
        if (plain.isBlank()) return ""
        return runCatching { protector.protect(plain) }
            .getOrElse { failure ->
                Timber.w(failure, "event=forward_secret_encrypt_failed")
                null
            }
    }

    private fun decrypt(key: String): String {
        val blob = preferences.getString(key, null)?.takeIf(String::isNotEmpty) ?: return ""
        val revealed = protector.reveal(blob)
        if (revealed == null) {
            // Unreadable (key invalidated); drop it so the user re-enters it once.
            preferences.edit { remove(key) }
            return ""
        }
        return revealed
    }

    private companion object {
        const val PREFERENCES_NAME = "forward_config"
        const val KEY_ENABLED = "enabled"
        const val KEY_ACKNOWLEDGED = "risk_acknowledged"
        const val KEY_RULE_PACKAGES = "rule_packages"
        const val KEY_RULE_SENDER = "rule_sender_pattern"
        const val KEY_RULE_KEYWORD = "rule_keyword_pattern"
        const val KEY_RULE_PRESETS = "rule_presets"
        const val KEY_RULE_ONLY_LOCKED = "rule_only_locked"
        const val KEY_RULE_CONFIRM_DELAY = "rule_confirm_delay_seconds"
        const val KEY_RULE_MIN_AWAY = "rule_min_away_minutes"
        const val KEY_RULE_MIN_PRIORITY = "rule_min_priority"
        const val KEY_RULE_TARGETS = "rule_targets"
        const val KEY_BARK_SERVER = "bark_server"
        const val KEY_BARK_KEY = "bark_key_encrypted"
        const val KEY_WEBHOOK_URL = "webhook_url_encrypted"
        const val KEY_TELEGRAM_TOKEN = "telegram_token_encrypted"
        const val KEY_TELEGRAM_CHAT = "telegram_chat_id"
        const val KEY_CHARGE_ENABLED = "charge_enabled"
        const val KEY_CHARGE_HIGH_PRIORITY = "charge_high_priority"
        const val KEY_CHARGE_LOCAL_ALERT = "charge_local_alert"
        const val KEY_CHARGE_KEYWORDS = "charge_keywords"
        const val KEY_CHARGE_EXCLUDES = "charge_exclude_keywords"
        const val KEY_CHARGE_MERCHANTS = "charge_merchants"
        const val KEY_SMS_ENABLED = "sms_enabled"
        const val LIST_SEPARATOR = "\n"
    }
}
