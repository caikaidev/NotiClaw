package dev.ian.noticlaw.ear

import android.content.Context
import androidx.core.content.edit
import dev.ian.noticlaw.domain.ear.ConnectedHeadphone
import dev.ian.noticlaw.domain.ear.EarBriefScope
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.EarTtsEnginePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists user-configured ear briefing settings and trusted Bluetooth headphone names locally.
 * Contains no secrets or notification content.
 */
class EarConfigStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    private val _config = MutableStateFlow(load())
    val config: StateFlow<EarBriefingConfig> = _config.asStateFlow()

    fun update(transform: (EarBriefingConfig) -> EarBriefingConfig) {
        val updated = sanitize(transform(_config.value))
        save(updated)
    }

    fun setEnabled(enabled: Boolean) {
        update { it.copy(enabled = enabled) }
    }

    fun addTrustedBluetoothDevice(name: String) {
        val normalized = ConnectedHeadphone.normalizeDeviceName(name)
        if (normalized.isEmpty()) return
        update { current ->
            val exists = current.trustedBluetoothDevices.any { it.equals(normalized, ignoreCase = true) }
            if (exists) current else current.copy(
                trustedBluetoothDevices = current.trustedBluetoothDevices + normalized
            )
        }
    }

    fun removeTrustedBluetoothDevice(name: String) {
        val normalized = ConnectedHeadphone.normalizeDeviceName(name)
        if (normalized.isEmpty()) return
        update { current ->
            current.copy(
                trustedBluetoothDevices = current.trustedBluetoothDevices.filterNot {
                    it.equals(normalized, ignoreCase = true)
                }.toSet()
            )
        }
    }

    private fun save(config: EarBriefingConfig) {
        preferences.edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putString(KEY_PLAYBACK_MODE, config.playbackMode.name)
            putBoolean(KEY_LEARNING_MODE_ENABLED, config.learningModeEnabled)
            putString(KEY_TTS_ENGINE, config.ttsEngine.name)
            putInt(KEY_TTS_LIGHT_SPEAKER, config.ttsLightSpeakerId)
            putInt(KEY_TTS_FLAGSHIP_SPEAKER, config.ttsFlagshipSpeakerId)
            putBoolean(KEY_ONLY_LOCKED_OR_SCREEN_OFF, config.onlyWhenLockedOrScreenOff)
            putBoolean(KEY_ONLY_HIGH_PRIORITY, config.onlyHighPriority)
            putBoolean(KEY_FILTER_GROUP_CHATS, config.filterGroupChats)
            putString(KEY_BRIEF_SCOPE, config.briefScope.name)
            putBoolean(KEY_ANNOUNCE_HIDDEN_CONTENT, config.announceHiddenContent)
            putBoolean(KEY_MASK_CHARGE_AMOUNTS, config.maskChargeAmounts)
            putBoolean(KEY_ALLOW_REMOTE_TRANSLATION, config.allowRemoteTranslation)
            putBoolean(KEY_ALLOW_CLOUD_PRIVATE_CHATS, config.allowCloudPrivateChats)
            putFloat(KEY_SPEECH_RATE, config.speechRate)
            putFloat(KEY_SLOW_SPEECH_RATE, config.slowSpeechRate)
            putInt(KEY_NORMAL_REPEAT_COUNT, config.normalRepeatCount)
            putInt(KEY_SLOW_REPEAT_COUNT, config.slowRepeatCount)
            putBoolean(KEY_REPEAT_KEY_PHRASES, config.repeatKeyPhrases)
            putInt(KEY_KEY_PHRASE_REPEAT_COUNT, config.keyPhraseRepeatCount)
            putLong(KEY_PAUSE_BETWEEN_PASSES_MS, config.pauseBetweenPassesMillis)
            putInt(KEY_DAILY_QUOTA_LIMIT, config.dailyQuotaLimit)
            putBoolean(KEY_TEMPLATE_FAMILIARITY_DECAY, config.templateFamiliarityDecayEnabled)
            putStringSet(KEY_TRUSTED_BT_DEVICES, config.trustedBluetoothDevices)
            putInt(KEY_MAX_PER_MINUTE, config.maxPerMinute)
        }
        _config.value = config
    }

    private fun load(): EarBriefingConfig {
        val modeName = preferences.getString(KEY_PLAYBACK_MODE, EarPlaybackMode.ENGLISH_ONLY.name)
        val mode = EarPlaybackMode.entries.firstOrNull { it.name == modeName }
            ?: EarPlaybackMode.ENGLISH_ONLY
        val engineName = preferences.getString(KEY_TTS_ENGINE, EarTtsEnginePreference.SHERPA_LIGHT.name)
        val engine = EarTtsEnginePreference.entries.firstOrNull { it.name == engineName }
            ?: EarTtsEnginePreference.SHERPA_LIGHT
        val scopeName = preferences.getString(KEY_BRIEF_SCOPE, null)
        val scope = EarBriefScope.entries.firstOrNull { it.name == scopeName }
            ?: EarBriefScope.MONITORED_AND_CHAT_APPS
        val trusted = preferences.getStringSet(KEY_TRUSTED_BT_DEVICES, emptySet())
            .orEmpty()
            .map(ConnectedHeadphone::normalizeDeviceName)
            .filter(String::isNotEmpty)
            .toSet()
        return sanitize(
            EarBriefingConfig(
                enabled = preferences.getBoolean(KEY_ENABLED, false),
                playbackMode = mode,
                learningModeEnabled = preferences.getBoolean(KEY_LEARNING_MODE_ENABLED, true),
                ttsEngine = engine,
                ttsLightSpeakerId = preferences.getInt(
                    KEY_TTS_LIGHT_SPEAKER,
                    EarTtsCatalog.LIGHTWEIGHT.defaultSpeakerId
                ),
                ttsFlagshipSpeakerId = preferences.getInt(
                    KEY_TTS_FLAGSHIP_SPEAKER,
                    EarTtsCatalog.FLAGSHIP.defaultSpeakerId
                ),
                onlyWhenLockedOrScreenOff = preferences.getBoolean(KEY_ONLY_LOCKED_OR_SCREEN_OFF, true),
                onlyHighPriority = preferences.getBoolean(KEY_ONLY_HIGH_PRIORITY, false),
                filterGroupChats = preferences.getBoolean(KEY_FILTER_GROUP_CHATS, true),
                briefScope = scope,
                announceHiddenContent = preferences.getBoolean(KEY_ANNOUNCE_HIDDEN_CONTENT, true),
                maskChargeAmounts = preferences.getBoolean(KEY_MASK_CHARGE_AMOUNTS, false),
                allowRemoteTranslation = preferences.getBoolean(KEY_ALLOW_REMOTE_TRANSLATION, false),
                allowCloudPrivateChats = preferences.getBoolean(KEY_ALLOW_CLOUD_PRIVATE_CHATS, false),
                speechRate = preferences.getFloat(KEY_SPEECH_RATE, EarBriefingConfig.DEFAULT_SPEECH_RATE),
                slowSpeechRate = preferences.getFloat(KEY_SLOW_SPEECH_RATE, EarBriefingConfig.DEFAULT_SLOW_SPEECH_RATE),
                normalRepeatCount = preferences.getInt(
                    KEY_NORMAL_REPEAT_COUNT,
                    EarBriefingConfig.DEFAULT_NORMAL_REPEAT_COUNT
                ),
                slowRepeatCount = preferences.getInt(
                    KEY_SLOW_REPEAT_COUNT,
                    EarBriefingConfig.DEFAULT_SLOW_REPEAT_COUNT
                ),
                repeatKeyPhrases = preferences.getBoolean(KEY_REPEAT_KEY_PHRASES, true),
                keyPhraseRepeatCount = preferences.getInt(
                    KEY_KEY_PHRASE_REPEAT_COUNT,
                    EarBriefingConfig.DEFAULT_KEY_PHRASE_REPEAT_COUNT
                ),
                pauseBetweenPassesMillis = preferences.getLong(
                    KEY_PAUSE_BETWEEN_PASSES_MS,
                    EarBriefingConfig.DEFAULT_PAUSE_MILLIS
                ),
                dailyQuotaLimit = preferences.getInt(
                    KEY_DAILY_QUOTA_LIMIT,
                    EarBriefingConfig.DEFAULT_DAILY_QUOTA_LIMIT
                ),
                templateFamiliarityDecayEnabled = preferences.getBoolean(
                    KEY_TEMPLATE_FAMILIARITY_DECAY,
                    true
                ),
                trustedBluetoothDevices = trusted,
                maxPerMinute = preferences.getInt(KEY_MAX_PER_MINUTE, EarBriefingConfig.DEFAULT_MAX_PER_MINUTE)
            )
        )
    }

    private fun sanitize(config: EarBriefingConfig): EarBriefingConfig = config.copy(
        ttsLightSpeakerId = EarTtsCatalog.LIGHTWEIGHT.resolveSpeakerId(config.ttsLightSpeakerId),
        ttsFlagshipSpeakerId = EarTtsCatalog.FLAGSHIP.resolveSpeakerId(config.ttsFlagshipSpeakerId),
        speechRate = config.speechRate.coerceIn(
            EarBriefingConfig.MIN_SPEECH_RATE,
            EarBriefingConfig.MAX_SPEECH_RATE
        ),
        slowSpeechRate = config.slowSpeechRate.coerceIn(
            EarBriefingConfig.MIN_SLOW_SPEECH_RATE,
            EarBriefingConfig.MAX_SLOW_SPEECH_RATE
        ),
        normalRepeatCount = config.normalRepeatCount.coerceIn(0, EarBriefingConfig.MAX_REPEAT_COUNT),
        slowRepeatCount = config.slowRepeatCount.coerceIn(0, EarBriefingConfig.MAX_REPEAT_COUNT),
        keyPhraseRepeatCount = config.keyPhraseRepeatCount.coerceIn(
            0,
            EarBriefingConfig.MAX_KEY_PHRASE_REPEAT_COUNT
        ),
        pauseBetweenPassesMillis = config.pauseBetweenPassesMillis.coerceIn(
            EarBriefingConfig.MIN_PAUSE_MILLIS,
            EarBriefingConfig.MAX_PAUSE_MILLIS
        ),
        dailyQuotaLimit = config.dailyQuotaLimit.coerceIn(0, EarBriefingConfig.MAX_DAILY_QUOTA_LIMIT),
        maxPerMinute = config.maxPerMinute.coerceIn(1, 20),
        trustedBluetoothDevices = config.trustedBluetoothDevices
            .map(ConnectedHeadphone::normalizeDeviceName)
            .filter(String::isNotEmpty)
            .toSet()
    )

    companion object {
        const val PREFERENCES_NAME = "ear_briefing_config"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PLAYBACK_MODE = "playback_mode"
        private const val KEY_LEARNING_MODE_ENABLED = "learning_mode_enabled"
        private const val KEY_TTS_ENGINE = "tts_engine"
        private const val KEY_TTS_LIGHT_SPEAKER = "tts_light_speaker"
        private const val KEY_TTS_FLAGSHIP_SPEAKER = "tts_flagship_speaker"
        private const val KEY_ONLY_LOCKED_OR_SCREEN_OFF = "only_locked_or_screen_off"
        private const val KEY_ONLY_HIGH_PRIORITY = "only_high_priority"
        private const val KEY_FILTER_GROUP_CHATS = "filter_group_chats"
        private const val KEY_BRIEF_SCOPE = "brief_scope"
        private const val KEY_ANNOUNCE_HIDDEN_CONTENT = "announce_hidden_content"
        private const val KEY_MASK_CHARGE_AMOUNTS = "mask_charge_amounts"
        private const val KEY_ALLOW_REMOTE_TRANSLATION = "allow_remote_translation"
        private const val KEY_ALLOW_CLOUD_PRIVATE_CHATS = "allow_cloud_private_chats"
        private const val KEY_SPEECH_RATE = "speech_rate"
        private const val KEY_SLOW_SPEECH_RATE = "slow_speech_rate"
        private const val KEY_NORMAL_REPEAT_COUNT = "normal_repeat_count"
        private const val KEY_SLOW_REPEAT_COUNT = "slow_repeat_count"
        private const val KEY_REPEAT_KEY_PHRASES = "repeat_key_phrases"
        private const val KEY_KEY_PHRASE_REPEAT_COUNT = "key_phrase_repeat_count"
        private const val KEY_PAUSE_BETWEEN_PASSES_MS = "pause_between_passes_ms"
        private const val KEY_DAILY_QUOTA_LIMIT = "daily_quota_limit"
        private const val KEY_TEMPLATE_FAMILIARITY_DECAY = "template_familiarity_decay"
        private const val KEY_TRUSTED_BT_DEVICES = "trusted_bt_devices"
        private const val KEY_MAX_PER_MINUTE = "max_per_minute"
    }
}
