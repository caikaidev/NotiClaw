package dev.ian.noticlaw.domain.ear

enum class EarPlaybackMode {
    /** Natural spoken English only (default for active listening). */
    ENGLISH_ONLY,

    /** Spoken English first, followed by a brief Chinese meaning. */
    ENGLISH_THEN_BRIEF_ZH
}

enum class EarTtsEnginePreference {
    /** Default on-device neural TTS: KittenTTS Nano v0.8 INT8 via sherpa-onnx. */
    SHERPA_LIGHT,

    /** Optional flagship neural TTS: Kokoro-82M INT8 via sherpa-onnx. */
    SHERPA_FLAGSHIP,

    /** Fallback Android system offline TextToSpeech engine. */
    SYSTEM;

    fun toModelTier(): TtsModelTier? = when (this) {
        SHERPA_LIGHT -> TtsModelTier.LIGHTWEIGHT
        SHERPA_FLAGSHIP -> TtsModelTier.FLAGSHIP
        SYSTEM -> null
    }
}

enum class HeadphoneKind {
    WIRED,
    BLUETOOTH
}

data class ConnectedHeadphone(
    val id: String,
    val name: String,
    val kind: HeadphoneKind
) {
    val normalizedName: String
        get() = normalizeDeviceName(name)

    companion object {
        fun normalizeDeviceName(raw: String): String =
            raw.trim().replace(Regex("""\s+"""), " ")
    }
}

data class HeadphoneConnectionState(
    val connectedDevices: List<ConnectedHeadphone> = emptyList(),
    val routedToSpeaker: Boolean = false,
    val routeVerified: Boolean = true
) {
    val hasWiredHeadphone: Boolean
        get() = connectedDevices.any { it.kind == HeadphoneKind.WIRED }

    fun trustedBluetoothDevices(trustedNames: Set<String>): List<ConnectedHeadphone> {
        val normalizedTrusted = trustedNames
            .map(ConnectedHeadphone::normalizeDeviceName)
            .filter(String::isNotEmpty)
            .map(String::lowercase)
            .toSet()
        return connectedDevices.filter { device ->
            device.kind == HeadphoneKind.BLUETOOTH &&
                device.normalizedName.lowercase() in normalizedTrusted
        }
    }

    fun untrustedBluetoothDevices(trustedNames: Set<String>): List<ConnectedHeadphone> {
        val trustedIds = trustedBluetoothDevices(trustedNames).map(ConnectedHeadphone::id).toSet()
        return connectedDevices.filter { it.kind == HeadphoneKind.BLUETOOTH && it.id !in trustedIds }
    }

    fun hasEligibleOutput(trustedNames: Set<String>): Boolean =
        hasWiredHeadphone || trustedBluetoothDevices(trustedNames).isNotEmpty()
}

enum class AudioEnvironmentStatus {
    /** Safe and quiet: no call, navigation, audio, or video playback detected. */
    IDLE,

    /** Active phone call, VoIP call, or ringtone. */
    ACTIVE_CALL,

    /** Active turn-by-turn navigation guidance. */
    ACTIVE_NAVIGATION,

    /** Active audio or video playback (music, podcast, video, media session). */
    ACTIVE_MEDIA,

    /** Playback state could not be reliably verified (fail closed). */
    UNVERIFIABLE
}

data class EarBriefingConfig(
    val enabled: Boolean = false,
    val playbackMode: EarPlaybackMode = EarPlaybackMode.ENGLISH_ONLY,
    /** Learning Broadcast Mode: A2-B1 rewrite + Normal -> Pause -> Slow -> Key phrases. */
    val learningModeEnabled: Boolean = true,
    val ttsEngine: EarTtsEnginePreference = EarTtsEnginePreference.SHERPA_LIGHT,
    val ttsLightSpeakerId: Int = EarTtsCatalog.LIGHTWEIGHT.defaultSpeakerId,
    val ttsFlagshipSpeakerId: Int = EarTtsCatalog.FLAGSHIP.defaultSpeakerId,
    val onlyWhenLockedOrScreenOff: Boolean = true,
    val onlyHighPriority: Boolean = false,
    val filterGroupChats: Boolean = true,
    val briefScope: EarBriefScope = EarBriefScope.MONITORED_AND_CHAT_APPS,
    /** Speak a content-free notice ("New message from WeChat") when an app hides message text. */
    val announceHiddenContent: Boolean = true,
    val maskChargeAmounts: Boolean = false,
    val allowRemoteTranslation: Boolean = false,
    /** Sensitive private chats stay on-device by default; only opt-in lifts this for redacted cloud relay. */
    val allowCloudPrivateChats: Boolean = false,
    val speechRate: Float = DEFAULT_SPEECH_RATE,
    val slowSpeechRate: Float = DEFAULT_SLOW_SPEECH_RATE,
    val normalRepeatCount: Int = DEFAULT_NORMAL_REPEAT_COUNT,
    val slowRepeatCount: Int = DEFAULT_SLOW_REPEAT_COUNT,
    val repeatKeyPhrases: Boolean = true,
    val keyPhraseRepeatCount: Int = DEFAULT_KEY_PHRASE_REPEAT_COUNT,
    val pauseBetweenPassesMillis: Long = DEFAULT_PAUSE_MILLIS,
    /** Curated daily learning cap (default 10; 0 = unlimited). Over cap, only important items speak. */
    val dailyQuotaLimit: Int = DEFAULT_DAILY_QUOTA_LIMIT,
    /** Decay repetitive template classes (delivery / charge / ride) as the learner gets familiar. */
    val templateFamiliarityDecayEnabled: Boolean = true,
    val trustedBluetoothDevices: Set<String> = emptySet(),
    val maxPerMinute: Int = DEFAULT_MAX_PER_MINUTE
) {
    fun speakerIdFor(tier: TtsModelTier): Int = when (tier) {
        TtsModelTier.LIGHTWEIGHT -> ttsLightSpeakerId
        TtsModelTier.FLAGSHIP -> ttsFlagshipSpeakerId
    }

    companion object {
        const val DEFAULT_SPEECH_RATE = 1.0f
        const val MIN_SPEECH_RATE = 0.75f
        const val MAX_SPEECH_RATE = 1.4f
        const val DEFAULT_SLOW_SPEECH_RATE = 0.78f
        const val MIN_SLOW_SPEECH_RATE = 0.60f
        const val MAX_SLOW_SPEECH_RATE = 0.95f
        const val DEFAULT_NORMAL_REPEAT_COUNT = 1
        const val DEFAULT_SLOW_REPEAT_COUNT = 1
        const val MAX_REPEAT_COUNT = 3
        const val DEFAULT_KEY_PHRASE_REPEAT_COUNT = 1
        const val MAX_KEY_PHRASE_REPEAT_COUNT = 2
        const val DEFAULT_PAUSE_MILLIS = 700L
        const val MIN_PAUSE_MILLIS = 300L
        const val MAX_PAUSE_MILLIS = 1_500L
        const val DEFAULT_DAILY_QUOTA_LIMIT = 10
        const val MAX_DAILY_QUOTA_LIMIT = 50
        const val DEFAULT_MAX_PER_MINUTE = 6
    }
}
