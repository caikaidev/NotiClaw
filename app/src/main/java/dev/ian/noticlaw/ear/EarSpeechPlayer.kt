package dev.ian.noticlaw.ear

import android.media.AudioAttributes
import dev.ian.noticlaw.domain.ear.EarTtsEnginePreference
import dev.ian.noticlaw.domain.ear.SpokenBriefingScript
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.flow.StateFlow

enum class TtsQualityLevel {
    INITIALIZING,
    SHERPA_LOCAL_READY,
    SHERPA_NEEDS_MODEL,
    GOOGLE_OFFLINE_READY,
    SYSTEM_OFFLINE_READY,
    NO_OFFLINE_ENGLISH_VOICE,
    UNAVAILABLE
}

data class TtsEngineStatus(
    val quality: TtsQualityLevel = TtsQualityLevel.INITIALIZING,
    val preferredEngine: EarTtsEnginePreference = EarTtsEnginePreference.SHERPA_LIGHT,
    val activeTier: TtsModelTier? = TtsModelTier.LIGHTWEIGHT,
    val enginePackage: String? = null,
    val engineLabel: String? = null,
    val activeVoiceLabel: String? = null,
    val googleTtsInstalled: Boolean = false,
    val usingGoogleTts: Boolean = false,
    val usingLocalSherpa: Boolean = false,
    val degradedToSystem: Boolean = false,
    val degradationReason: String? = null,
    val offlineEnglishVoiceCount: Int = 0,
    val selectedEnglishVoiceName: String? = null,
    val offlineChineseAvailable: Boolean = false
) {
    val canSpeakOfflineEnglish: Boolean
        get() = quality == TtsQualityLevel.SHERPA_LOCAL_READY ||
            quality == TtsQualityLevel.GOOGLE_OFFLINE_READY ||
            quality == TtsQualityLevel.SYSTEM_OFFLINE_READY ||
            (quality == TtsQualityLevel.SHERPA_NEEDS_MODEL && degradedToSystem)
}

data class TtsSynthesisMetrics(
    val engineLabel: String,
    val tier: TtsModelTier?,
    val coldLoadMillis: Long,
    val ttfaMillis: Long,
    val totalSynthesisMillis: Long,
    val audioDurationMillis: Long,
    val chunkCount: Int,
    val sampleRate: Int
) {
    val rtf: Float
        get() = if (audioDurationMillis > 0L) {
            totalSynthesisMillis.toFloat() / audioDurationMillis.toFloat()
        } else {
            0f
        }
}

data class TtsTestResult(
    val success: Boolean,
    val usedSystemFallback: Boolean = false,
    val metrics: TtsSynthesisMetrics? = null,
    val errorReason: String? = null
)

/**
 * Common speech player abstraction for Ear Briefing so [EarBriefingCoordinator] is decoupled
 * from the underlying TTS engine (sherpa-onnx + AudioTrack primary vs Android system TTS fallback).
 */
interface EarSpeechPlayer {
    val status: StateFlow<TtsEngineStatus>
    val isSpeaking: Boolean
    val speechAudioAttributes: AudioAttributes

    fun ensureInitialized()
    fun refreshStatus()
    fun stop()

    suspend fun speakBriefing(
        script: SpokenBriefingScript,
        speechRate: Float,
        verifyStillAllowed: () -> Boolean
    ): Boolean

    suspend fun speakTestSample(speechRate: Float): Boolean

    suspend fun speakTestSampleDetailed(speechRate: Float): TtsTestResult =
        TtsTestResult(success = speakTestSample(speechRate), usedSystemFallback = true)

    fun releaseForMemoryPressure(reason: String)

    fun shutdown()
}
