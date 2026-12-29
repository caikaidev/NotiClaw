package dev.ian.noticlaw.ear

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarLearningScriptBuilder
import dev.ian.noticlaw.domain.ear.EarPlaybackMode
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.EarTtsEnginePreference
import dev.ian.noticlaw.domain.ear.EarTtsTextPreprocessor
import dev.ian.noticlaw.domain.ear.SpokenBriefingScript
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Primary [EarSpeechPlayer] combining on-device sherpa-onnx + AudioTrack PCM playback
 * with automatic fail-safe degradation to offline [AndroidTtsPlayer].
 *
 * Playback policy:
 * - Default engine is sherpa-onnx Lightweight (KittenTTS Nano INT8); users can switch to
 *   Flagship (Kokoro-82M INT8) or System TTS in Settings.
 * - If the selected sherpa-onnx model pack is missing, corrupt, or fails during synthesis,
 *   seamlessly degrades to offline system TTS without crashing.
 * - In `ENGLISH_THEN_BRIEF_ZH` mode, English speaks via sherpa-onnx while the optional brief
 *   Chinese hint uses offline system Chinese TTS (avoiding extra Chinese model footprint).
 * - Preserves AudioFocus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`), `USAGE_ASSISTANT` +
 *   `CONTENT_TYPE_SPEECH`, 20s bounded `PARTIAL_WAKE_LOCK`, 300ms Bluetooth lead-in silence,
 *   and <10ms headphone-unplug instant stop.
 */
class CompositeEarSpeechPlayer(
    context: Context,
    scope: CoroutineScope,
    private val configStore: EarConfigStore,
    private val modelManager: TtsModelManager,
    private val sherpaEngine: SherpaOnnxTtsEngine,
    private val systemTtsPlayer: AndroidTtsPlayer,
    private val pcmPlayer: PcmAudioTrackPlayer = PcmAudioTrackPlayer()
) : EarSpeechPlayer {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val speakMutex = Mutex()
    private val speakingFlag = AtomicBoolean(false)
    private val runtimeDegradationReason = MutableStateFlow<String?>(null)

    override val speechAudioAttributes: AudioAttributes = systemTtsPlayer.speechAudioAttributes

    override val isSpeaking: Boolean
        get() = speakingFlag.get() || systemTtsPlayer.isSpeaking

    override val status: StateFlow<TtsEngineStatus> = combine(
        configStore.config,
        modelManager.packStates,
        systemTtsPlayer.status,
        runtimeDegradationReason
    ) { config, packs, sysStatus, runtimeError ->
        buildCompositeStatus(config, packs, sysStatus, runtimeError)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = buildCompositeStatus(
            configStore.config.value,
            modelManager.packStates.value,
            systemTtsPlayer.status.value,
            null
        )
    )

    override fun ensureInitialized() {
        modelManager.refreshStates()
        // Keep system TTS initialized as ready fallback & Chinese-hint provider.
        systemTtsPlayer.ensureInitialized()
    }

    override fun refreshStatus() {
        runtimeDegradationReason.value = null
        modelManager.refreshStates()
        systemTtsPlayer.refreshStatus()
    }

    override fun stop() {
        speakingFlag.set(false)
        sherpaEngine.requestAbort()
        pcmPlayer.stopImmediate()
        systemTtsPlayer.stop()
    }

    override suspend fun speakBriefing(
        script: SpokenBriefingScript,
        speechRate: Float,
        verifyStillAllowed: () -> Boolean
    ): Boolean {
        val config = configStore.config.value
        val safeScript = EarLanguageGuard.enforcePlaybackMode(script, config.playbackMode)
        if (safeScript == null) {
            Timber.w("event=ear_player_blocked_non_english mode=%s", config.playbackMode)
            return false
        }

        val tier = config.ttsEngine.toModelTier()
            ?: return systemTtsPlayer.speakBriefing(safeScript, speechRate, verifyStillAllowed)

        val resolved = modelManager.resolveVerifiedModel(tier)
        if (resolved == null) {
            Timber.i(
                "event=ear_sherpa_fallback_to_system tier=%s reason=model_missing_or_unverified",
                tier
            )
            return systemTtsPlayer.speakBriefing(safeScript, speechRate, verifyStillAllowed)
        }

        val sherpaSegments = buildSherpaSegments(safeScript, speechRate)
        if (sherpaSegments == null) {
            Timber.w("event=ear_sherpa_blocked_unsafe_preprocessed mode=%s", config.playbackMode)
            return false
        }

        val sherpaOutcome = speakWithSherpaLocked(
            resolved = resolved,
            segments = sherpaSegments,
            speakerId = resolved.spec.resolveSpeakerId(config.speakerIdFor(tier)),
            speechRate = speechRate,
            chineseHint = safeScript.chineseHintSpeech,
            requireAudioFocusAndWakeLock = true,
            verifyStillAllowed = verifyStillAllowed
        )

        return when (sherpaOutcome) {
            is SherpaSpeakOutcome.Spoken -> {
                runtimeDegradationReason.value = null
                true
            }
            SherpaSpeakOutcome.Aborted -> false
            is SherpaSpeakOutcome.EngineFailed -> {
                runtimeDegradationReason.value = sherpaOutcome.reason
                Timber.w(
                    "event=ear_sherpa_fallback_to_system tier=%s reason=%s",
                    tier,
                    sherpaOutcome.reason
                )
                if (!verifyStillAllowed()) return false
                val latestSafeScript = EarLanguageGuard.enforcePlaybackMode(
                    safeScript,
                    configStore.config.value.playbackMode
                ) ?: return false
                systemTtsPlayer.speakBriefing(latestSafeScript, speechRate, verifyStillAllowed)
            }
        }
    }

    override suspend fun speakTestSample(speechRate: Float): Boolean =
        speakTestSampleDetailed(speechRate).success

    override suspend fun speakTestSampleDetailed(speechRate: Float): TtsTestResult {
        val config = configStore.config.value
        val tier = config.ttsEngine.toModelTier()
        if (tier == null) {
            val ok = systemTtsPlayer.speakTestSample(speechRate)
            return TtsTestResult(
                success = ok,
                usedSystemFallback = true,
                errorReason = if (ok) null else "system_tts_unavailable"
            )
        }

        val resolved = modelManager.resolveVerifiedModel(tier)
        if (resolved == null) {
            Timber.i("event=ear_test_fallback_to_system tier=%s reason=model_missing", tier)
            val ok = systemTtsPlayer.speakTestSample(speechRate)
            return TtsTestResult(
                success = ok,
                usedSystemFallback = true,
                errorReason = if (ok) null else "model_missing_and_system_unavailable"
            )
        }

        val sampleScript = buildTestSampleScript(config)
        val sherpaSegments = buildSherpaSegments(sampleScript, speechRate)
            ?: return TtsTestResult(success = false, errorReason = "empty_test_sample")
        val outcome = speakWithSherpaLocked(
            resolved = resolved,
            segments = sherpaSegments,
            speakerId = resolved.spec.resolveSpeakerId(config.speakerIdFor(tier)),
            speechRate = speechRate,
            chineseHint = null,
            requireAudioFocusAndWakeLock = false,
            verifyStillAllowed = { true }
        )

        return when (outcome) {
            is SherpaSpeakOutcome.Spoken -> {
                runtimeDegradationReason.value = null
                TtsTestResult(
                    success = true,
                    usedSystemFallback = false,
                    metrics = outcome.metrics
                )
            }
            SherpaSpeakOutcome.Aborted -> TtsTestResult(
                success = false,
                errorReason = "aborted"
            )
            is SherpaSpeakOutcome.EngineFailed -> {
                runtimeDegradationReason.value = outcome.reason
                Timber.w("event=ear_test_fallback_to_system tier=%s reason=%s", tier, outcome.reason)
                val ok = systemTtsPlayer.speakTestSample(speechRate)
                TtsTestResult(
                    success = ok,
                    usedSystemFallback = true,
                    errorReason = if (ok) null else outcome.reason
                )
            }
        }
    }

    override fun releaseForMemoryPressure(reason: String) {
        sherpaEngine.releaseAsync(reason)
    }

    override fun shutdown() {
        stop()
        sherpaEngine.releaseAsync("shutdown")
        systemTtsPlayer.shutdown()
    }

    private sealed interface SherpaSpeakOutcome {
        data class Spoken(val metrics: TtsSynthesisMetrics) : SherpaSpeakOutcome
        data object Aborted : SherpaSpeakOutcome
        data class EngineFailed(val reason: String) : SherpaSpeakOutcome
    }

    private fun buildTestSampleScript(config: EarBriefingConfig): SpokenBriefingScript =
        if (config.learningModeEnabled) {
            EarLearningScriptBuilder.build(
                englishSpeech = TEST_SAMPLE_LEARNING_ENGLISH,
                chineseHintSpeech = null,
                keyPhrases = TEST_SAMPLE_LEARNING_PHRASES,
                config = config
            )
        } else {
            SpokenBriefingScript(englishSpeech = TEST_SAMPLE_ENGLISH)
        }

    private fun buildSherpaSegments(
        script: SpokenBriefingScript,
        fallbackRate: Float
    ): List<SherpaSynthSegment>? {
        val rawSegments = script.effectiveSegments(fallbackRate)
        val built = mutableListOf<SherpaSynthSegment>()
        for (segment in rawSegments) {
            val preprocessed = EarTtsTextPreprocessor.preprocess(segment.text)
            if (!EarLanguageGuard.isSafeEnglishSpeech(preprocessed)) {
                return null
            }
            val chunks = EarTtsTextPreprocessor.splitIntoStreamingChunks(preprocessed)
            if (chunks.isEmpty()) continue
            val clampedSpeed = segment.speedMultiplier.coerceIn(
                EarBriefingConfig.MIN_SLOW_SPEECH_RATE,
                EarBriefingConfig.MAX_SPEECH_RATE
            )
            built += SherpaSynthSegment(
                chunks = chunks,
                speed = clampedSpeed,
                pauseAfterMillis = segment.pauseAfterMillis.coerceAtLeast(0L)
            )
        }
        return built.takeIf { it.isNotEmpty() }
    }

    private suspend fun speakWithSherpaLocked(
        resolved: ResolvedTtsModel,
        segments: List<SherpaSynthSegment>,
        speakerId: Int,
        speechRate: Float,
        chineseHint: String?,
        requireAudioFocusAndWakeLock: Boolean,
        verifyStillAllowed: () -> Boolean
    ): SherpaSpeakOutcome = speakMutex.withLock {
        if (!verifyStillAllowed()) return@withLock SherpaSpeakOutcome.Aborted

        val focusHandle = if (requireAudioFocusAndWakeLock) {
            val handle = acquireAudioFocus()
            if (!handle.granted) {
                Timber.w("event=ear_audio_focus_denied engine=sherpa")
                return@withLock SherpaSpeakOutcome.Aborted
            }
            handle
        } else {
            null
        }
        val wakeLock = if (requireAudioFocusAndWakeLock) acquireBoundedWakeLock() else null
        speakingFlag.set(true)
        var sessionStarted = false
        try {
            if (!verifyStillAllowed()) return@withLock SherpaSpeakOutcome.Aborted
            val rate = speechRate.coerceIn(
                EarBriefingConfig.MIN_SPEECH_RATE,
                EarBriefingConfig.MAX_SPEECH_RATE
            )

            val metrics = sherpaEngine.synthesizeSegmentsStreaming(
                resolved = resolved,
                segments = segments,
                speakerId = speakerId,
                shouldContinue = { speakingFlag.get() && verifyStillAllowed() },
                onSessionReady = { sampleRate ->
                    sessionStarted = pcmPlayer.beginSession(
                        sampleRate = sampleRate,
                        audioAttributes = speechAudioAttributes,
                        leadInSilenceMillis = if (requireAudioFocusAndWakeLock) {
                            PcmAudioTrackPlayer.BLUETOOTH_WAKE_PADDING_MILLIS
                        } else {
                            120
                        }
                    )
                    sessionStarted
                },
                onPcmChunk = { samples ->
                    pcmPlayer.writePcm(samples) { speakingFlag.get() && verifyStillAllowed() }
                }
            )

            if (sessionStarted) {
                if (metrics != null && speakingFlag.get() && verifyStillAllowed()) {
                    pcmPlayer.finishSession()
                } else {
                    pcmPlayer.stopImmediate()
                }
            }

            if (metrics == null) {
                return@withLock if (!speakingFlag.get() || !verifyStillAllowed()) {
                    SherpaSpeakOutcome.Aborted
                } else {
                    SherpaSpeakOutcome.EngineFailed("empty_synthesis_output")
                }
            }

            if (
                !chineseHint.isNullOrBlank() &&
                configStore.config.value.playbackMode == EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH &&
                speakingFlag.get() &&
                verifyStillAllowed()
            ) {
                delay(BILINGUAL_GAP_MILLIS)
                if (
                    configStore.config.value.playbackMode == EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH &&
                    speakingFlag.get() &&
                    verifyStillAllowed()
                ) {
                    systemTtsPlayer.speakChineseHintOnly(chineseHint, rate, verifyStillAllowed)
                }
            }

            SherpaSpeakOutcome.Spoken(metrics)
        } catch (cancellation: CancellationException) {
            pcmPlayer.stopImmediate()
            throw cancellation
        } catch (error: Throwable) {
            pcmPlayer.stopImmediate()
            Timber.e(error, "event=ear_sherpa_runtime_error pack=%s", resolved.spec.packId)
            SherpaSpeakOutcome.EngineFailed(error.message ?: error.javaClass.simpleName)
        } finally {
            speakingFlag.set(false)
            releaseWakeLock(wakeLock)
            if (focusHandle != null) {
                abandonAudioFocus(focusHandle)
            }
        }
    }

    private fun buildCompositeStatus(
        config: EarBriefingConfig,
        packs: Map<TtsModelTier, TtsPackInstallState>,
        sysStatus: TtsEngineStatus,
        runtimeError: String?
    ): TtsEngineStatus {
        val tier = config.ttsEngine.toModelTier()
            ?: return sysStatus.copy(
                preferredEngine = EarTtsEnginePreference.SYSTEM,
                activeTier = null,
                usingLocalSherpa = false,
                degradedToSystem = false,
                degradationReason = null
            )

        val spec = EarTtsCatalog.specFor(tier)
        val packState = packs[tier] ?: TtsPackInstallState.NotInstalled
        val voice = spec.voiceFor(config.speakerIdFor(tier))
        val isReady = packState is TtsPackInstallState.Ready && runtimeError == null

        return if (isReady) {
            sysStatus.copy(
                quality = TtsQualityLevel.SHERPA_LOCAL_READY,
                preferredEngine = config.ttsEngine,
                activeTier = tier,
                engineLabel = spec.displayName,
                activeVoiceLabel = "${voice.displayName} (${voice.accentTag})",
                usingLocalSherpa = true,
                degradedToSystem = false,
                degradationReason = null
            )
        } else {
            val systemCanFallback = sysStatus.quality == TtsQualityLevel.GOOGLE_OFFLINE_READY ||
                sysStatus.quality == TtsQualityLevel.SYSTEM_OFFLINE_READY
            val reason = runtimeError ?: when (packState) {
                is TtsPackInstallState.Error -> packState.reason
                else -> "model_not_installed"
            }
            sysStatus.copy(
                quality = TtsQualityLevel.SHERPA_NEEDS_MODEL,
                preferredEngine = config.ttsEngine,
                activeTier = tier,
                engineLabel = spec.displayName,
                activeVoiceLabel = "${voice.displayName} (${voice.accentTag})",
                usingLocalSherpa = false,
                degradedToSystem = systemCanFallback,
                degradationReason = reason
            )
        }
    }

    private data class FocusHandle(
        val granted: Boolean,
        val request: AudioFocusRequest? = null,
        val legacyListener: AudioManager.OnAudioFocusChangeListener? = null
    )

    private fun acquireAudioFocus(): FocusHandle {
        val manager = audioManager ?: return FocusHandle(granted = false)
        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            if (
                focusChange == AudioManager.AUDIOFOCUS_LOSS ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            ) {
                Timber.i("event=ear_audio_focus_lost engine=sherpa change=%d", focusChange)
                stop()
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAudioAttributes)
                .setOnAudioFocusChangeListener(listener)
                .setWillPauseWhenDucked(true)
                .build()
            val result = runCatching { manager.requestAudioFocus(request) }
                .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            FocusHandle(
                granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                request = request
            )
        } else {
            @Suppress("DEPRECATION")
            val result = runCatching {
                manager.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            FocusHandle(
                granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                legacyListener = listener
            )
        }
    }

    private fun abandonAudioFocus(handle: FocusHandle) {
        val manager = audioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && handle.request != null) {
                manager.abandonAudioFocusRequest(handle.request)
            } else if (handle.legacyListener != null) {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(handle.legacyListener)
            }
        }
    }

    private fun acquireBoundedWakeLock(): PowerManager.WakeLock? {
        val pm = powerManager ?: return null
        return runCatching {
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MILLIS)
            }
        }.onFailure {
            Timber.w(it, "event=ear_wakelock_acquire_failed")
        }.getOrNull()
    }

    private fun releaseWakeLock(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        runCatching {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    companion object {
        private const val BILINGUAL_GAP_MILLIS = 350L
        private const val WAKE_LOCK_TIMEOUT_MILLIS = 45_000L
        private const val WAKE_LOCK_TAG = "NotiClaw:EarBriefingSherpa"
        const val TEST_SAMPLE_ENGLISH =
            "NotiClaw ear briefing is ready. Charge alert: ¥25.50 at Meituan Bike at 7:30 PM."
        const val TEST_SAMPLE_LEARNING_ENGLISH =
            "Your package is ready to pick up at the front gate."
        val TEST_SAMPLE_LEARNING_PHRASES = listOf("ready to", "pick up", "front gate")
    }
}
