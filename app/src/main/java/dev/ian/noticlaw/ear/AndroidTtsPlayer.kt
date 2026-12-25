package dev.ian.noticlaw.ear

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.SpokenBriefingScript
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline-only Android TextToSpeech player for ear briefings (fallback & Chinese-hint channel).
 *
 * Privacy and audio safety invariants:
 * - Strictly selects offline voices (!isNetworkConnectionRequired) and passes
 *   KEY_FEATURE_NETWORK_SYNTHESIS="false" so notification text never leaks to cloud TTS.
 * - Prefers Google TTS when installed and reports quality diagnostics to Settings UI.
 * - Plays a 300ms silence lead-in to wake Bluetooth A2DP DACs without clipping the first word.
 * - Acquires transient audio focus and stops immediately on any focus loss.
 * - Holds a bounded 20s PARTIAL_WAKE_LOCK only while speaking, releasing in finally.
 */
class AndroidTtsPlayer(
    context: Context,
    private val isChineseHintAllowed: () -> Boolean = { true }
) : EarSpeechPlayer {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val speakMutex = Mutex()
    private val enqueueLock = Any()
    private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val speakingFlag = AtomicBoolean(false)

    private val _status = MutableStateFlow(TtsEngineStatus())
    override val status: StateFlow<TtsEngineStatus> = _status.asStateFlow()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var initDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var selectedEnglishVoice: Voice? = null

    @Volatile
    private var selectedChineseVoice: Voice? = null

    override val isSpeaking: Boolean
        get() = speakingFlag.get()

    override val speechAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    override fun ensureInitialized() {
        if (tts != null && initDeferred?.isCompleted == true) {
            inspectEngine(tts)
            return
        }
        synchronized(this) {
            if (tts != null) return
            val deferred = CompletableDeferred<Boolean>()
            initDeferred = deferred
            _status.value = TtsEngineStatus(quality = TtsQualityLevel.INITIALIZING)
            try {
                // Probe default engine first, and if Google TTS is installed while default is OEM
                // we still let the user know in Settings and prefer Google TTS when available.
                val preferredEngine = resolvePreferredEngine()
                val instance = if (preferredEngine != null) {
                    TextToSpeech(appContext, { statusCode ->
                        onTtsInit(statusCode, deferred)
                    }, preferredEngine)
                } else {
                    TextToSpeech(appContext) { statusCode ->
                        onTtsInit(statusCode, deferred)
                    }
                }
                tts = instance
            } catch (failure: Exception) {
                Timber.w(failure, "event=ear_tts_create_failed")
                _status.value = TtsEngineStatus(quality = TtsQualityLevel.UNAVAILABLE)
                deferred.complete(false)
            }
        }
    }

    override fun refreshStatus() {
        val existing = tts
        if (existing != null && initDeferred?.isCompleted == true) {
            inspectEngine(existing)
        } else {
            ensureInitialized()
        }
    }

    /**
     * Immediately halts all TTS playback (e.g. headphone unplugged, noisy audio, focus loss).
     */
    override fun stop() {
        speakingFlag.set(false)
        synchronized(enqueueLock) { runCatching { tts?.stop() } }
        val keys = pendingUtterances.keys.toList()
        keys.forEach { key ->
            pendingUtterances.remove(key)?.complete(false)
        }
    }

    override suspend fun speakBriefing(
        script: SpokenBriefingScript,
        speechRate: Float,
        verifyStillAllowed: () -> Boolean
    ): Boolean = speakMutex.withLock {
        if (!EarLanguageGuard.isSafeEnglishSpeech(script.englishSpeech)) {
            Timber.w("event=ear_system_tts_blocked_non_english")
            return@withLock false
        }
        val ready = awaitReady()
        if (!ready) return@withLock false
        val engine = tts ?: return@withLock false
        val englishVoice = selectedEnglishVoice
        if (!_status.value.canSpeakOfflineEnglish || englishVoice == null) {
            Timber.w("event=ear_tts_no_offline_english_voice")
            return@withLock false
        }
        if (!verifyStillAllowed()) return@withLock false

        val focusHandle = acquireAudioFocus()
        if (!focusHandle.granted) {
            Timber.w("event=ear_audio_focus_denied")
            return@withLock false
        }
        val wakeLock = acquireBoundedWakeLock()
        speakingFlag.set(true)
        try {
            if (!verifyStillAllowed()) return@withLock false
            val rate = speechRate.coerceIn(
                EarBriefingConfig.MIN_SPEECH_RATE,
                EarBriefingConfig.MAX_SPEECH_RATE
            )
            engine.setSpeechRate(rate)
            engine.setAudioAttributes(speechAudioAttributes)

            // 300ms silent lead-in wakes Bluetooth A2DP DACs so the first word is not clipped.
            val padId = "ear_pad_${UUID.randomUUID()}"
            engine.playSilentUtterance(BLUETOOTH_WAKE_PADDING_MILLIS, TextToSpeech.QUEUE_FLUSH, padId)

            val segments = script.effectiveSegments(rate)
            var allSegmentsOk = true
            for ((index, segment) in segments.withIndex()) {
                if (!verifyStillAllowed() || !speakingFlag.get()) {
                    return@withLock false
                }
                if (!EarLanguageGuard.isSafeEnglishSpeech(segment.text)) {
                    Timber.w("event=ear_system_tts_blocked_non_english_segment index=%d", index)
                    return@withLock false
                }
                val segRate = segment.speedMultiplier.coerceIn(
                    EarBriefingConfig.MIN_SLOW_SPEECH_RATE,
                    EarBriefingConfig.MAX_SPEECH_RATE
                )
                engine.setSpeechRate(segRate)
                val segOk = speakSegment(
                    engine = engine,
                    text = segment.text,
                    voice = englishVoice,
                    queueMode = TextToSpeech.QUEUE_ADD
                )
                if (!segOk || !verifyStillAllowed()) {
                    allSegmentsOk = false
                    break
                }
                if (segment.pauseAfterMillis > 0L && index < segments.lastIndex) {
                    val pauseId = "ear_pause_${UUID.randomUUID()}"
                    engine.playSilentUtterance(segment.pauseAfterMillis, TextToSpeech.QUEUE_ADD, pauseId)
                }
            }
            if (!allSegmentsOk || !verifyStillAllowed()) {
                return@withLock allSegmentsOk
            }

            engine.setSpeechRate(rate)
            val zhHint = script.chineseHintSpeech
            val zhVoice = selectedChineseVoice
            if (!zhHint.isNullOrBlank() && zhVoice != null && isChineseHintAllowed() && verifyStillAllowed()) {
                val gapId = "ear_gap_${UUID.randomUUID()}"
                engine.playSilentUtterance(BILINGUAL_GAP_MILLIS, TextToSpeech.QUEUE_ADD, gapId)
                speakSegment(
                    engine = engine,
                    text = zhHint,
                    voice = zhVoice,
                    queueMode = TextToSpeech.QUEUE_ADD
                )
            }
            true
        } finally {
            speakingFlag.set(false)
            releaseWakeLock(wakeLock)
            abandonAudioFocus(focusHandle)
        }
    }

    /**
     * Speaks only the optional brief Chinese meaning when English was already synthesized
     * by sherpa-onnx. Caller holds audio focus and wake lock.
     */
    suspend fun speakChineseHintOnly(
        chineseHint: String,
        speechRate: Float,
        verifyStillAllowed: () -> Boolean
    ): Boolean = speakMutex.withLock {
        if (chineseHint.isBlank() || !isChineseHintAllowed() || !verifyStillAllowed()) return@withLock false
        val ready = awaitReady()
        if (!ready) return@withLock false
        val engine = tts ?: return@withLock false
        val zhVoice = selectedChineseVoice ?: return@withLock false
        speakingFlag.set(true)
        try {
            if (!verifyStillAllowed()) return@withLock false
            engine.setSpeechRate(
                speechRate.coerceIn(
                    EarBriefingConfig.MIN_SPEECH_RATE,
                    EarBriefingConfig.MAX_SPEECH_RATE
                )
            )
            engine.setAudioAttributes(speechAudioAttributes)
            speakSegment(
                engine = engine,
                text = chineseHint,
                voice = zhVoice,
                queueMode = TextToSpeech.QUEUE_FLUSH
            )
        } finally {
            speakingFlag.set(false)
        }
    }

    /**
     * Foreground user-initiated TTS quality test from the Settings screen.
     * Still enforces offline-only English voice synthesis.
     */
    override suspend fun speakTestSample(speechRate: Float): Boolean = speakMutex.withLock {
        val ready = awaitReady()
        if (!ready) return@withLock false
        val engine = tts ?: return@withLock false
        val englishVoice = selectedEnglishVoice
        if (!_status.value.canSpeakOfflineEnglish || englishVoice == null) {
            return@withLock false
        }
        speakingFlag.set(true)
        try {
            engine.setSpeechRate(
                speechRate.coerceIn(
                    EarBriefingConfig.MIN_SPEECH_RATE,
                    EarBriefingConfig.MAX_SPEECH_RATE
                )
            )
            engine.setAudioAttributes(speechAudioAttributes)
            speakSegment(
                engine = engine,
                text = TEST_SAMPLE_ENGLISH,
                voice = englishVoice,
                queueMode = TextToSpeech.QUEUE_FLUSH
            )
        } finally {
            speakingFlag.set(false)
        }
    }

    override fun releaseForMemoryPressure(reason: String) {
        // System TTS runs in a separate OS service process; stop any active playback if needed.
        if (!isSpeaking) return
        Timber.i("event=ear_system_tts_trim_noop reason=%s", reason)
    }

    override fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        initDeferred = null
    }

    private suspend fun awaitReady(): Boolean {
        ensureInitialized()
        val deferred = initDeferred ?: return false
        return withTimeoutOrNull(TTS_INIT_TIMEOUT_MILLIS) { deferred.await() } ?: false
    }

    private suspend fun speakSegment(
        engine: TextToSpeech,
        text: String,
        voice: Voice,
        queueMode: Int
    ): Boolean = withContext(Dispatchers.Default) {
        val utteranceId = "ear_utt_${UUID.randomUUID()}"
        val done = CompletableDeferred<Boolean>()

        val params = Bundle().apply {
            // Strictly prohibit cloud synthesis so notification text stays on-device.
            @Suppress("DEPRECATION")
            putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
        }

        engine.voice = voice
        // An unplug can occur while switching dispatchers or preparing the voice. Either
        // stop() wins and we skip the utterance, or it flushes this enqueue afterwards.
        val enqueueStatus = synchronized(enqueueLock) {
            if (!speakingFlag.get()) return@withContext false
            pendingUtterances[utteranceId] = done
            engine.speak(text, queueMode, params, utteranceId)
        }
        if (enqueueStatus != TextToSpeech.SUCCESS) {
            pendingUtterances.remove(utteranceId)
            Timber.w("event=ear_tts_speak_enqueue_failed status=%d", enqueueStatus)
            return@withContext false
        }

        val completed = withTimeoutOrNull(UTTERANCE_TIMEOUT_MILLIS) { done.await() } ?: false
        pendingUtterances.remove(utteranceId)
        completed
    }

    private fun onTtsInit(statusCode: Int, deferred: CompletableDeferred<Boolean>) {
        val engine = tts
        if (statusCode != TextToSpeech.SUCCESS || engine == null) {
            Timber.w("event=ear_tts_init_failed status=%d", statusCode)
            _status.value = TtsEngineStatus(quality = TtsQualityLevel.UNAVAILABLE)
            deferred.complete(false)
            return
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.complete(true)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.complete(false)
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                Timber.w("event=ear_tts_utterance_error code=%d", errorCode)
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.complete(false)
                }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                if (utteranceId != null) {
                    pendingUtterances.remove(utteranceId)?.complete(false)
                }
            }
        })
        inspectEngine(engine)
        deferred.complete(true)
    }

    private fun inspectEngine(engine: TextToSpeech?) {
        if (engine == null) {
            _status.value = TtsEngineStatus(quality = TtsQualityLevel.UNAVAILABLE)
            return
        }
        runCatching {
            val engines = engine.engines.orEmpty()
            val googleInstalled = engines.any { it.name == GOOGLE_TTS_PACKAGE }
            val activePackage = resolvePreferredEngine() ?: engine.defaultEngine
            val activeLabel = engines.firstOrNull { it.name == activePackage }?.label ?: activePackage
            val usingGoogle = activePackage == GOOGLE_TTS_PACKAGE

            val allVoices = engine.voices.orEmpty()
            val offlineEnglishVoices = allVoices.filter { voice ->
                voice.locale.language.equals("en", ignoreCase = true) &&
                    !voice.isNetworkConnectionRequired
            }
            val bestEnglish = pickBestEnglishVoice(offlineEnglishVoices)
            selectedEnglishVoice = bestEnglish

            val offlineChineseVoices = allVoices.filter { voice ->
                voice.locale.language.equals("zh", ignoreCase = true) &&
                    !voice.isNetworkConnectionRequired
            }
            selectedChineseVoice = offlineChineseVoices
                .sortedWith(
                    compareByDescending<Voice> { it.locale.country.equals("CN", ignoreCase = true) }
                        .thenByDescending { it.quality }
                        .thenBy { it.latency }
                )
                .firstOrNull()

            val quality = when {
                bestEnglish == null -> TtsQualityLevel.NO_OFFLINE_ENGLISH_VOICE
                usingGoogle -> TtsQualityLevel.GOOGLE_OFFLINE_READY
                else -> TtsQualityLevel.SYSTEM_OFFLINE_READY
            }
            _status.value = TtsEngineStatus(
                quality = quality,
                enginePackage = activePackage,
                engineLabel = activeLabel,
                googleTtsInstalled = googleInstalled,
                usingGoogleTts = usingGoogle,
                offlineEnglishVoiceCount = offlineEnglishVoices.size,
                selectedEnglishVoiceName = bestEnglish?.name,
                offlineChineseAvailable = selectedChineseVoice != null
            )
            Timber.i(
                "event=ear_tts_inspected engine=%s quality=%s offlineEn=%d offlineZh=%s",
                activePackage ?: "unknown",
                quality,
                offlineEnglishVoices.size,
                selectedChineseVoice != null
            )
        }.onFailure { failure ->
            Timber.w(failure, "event=ear_tts_inspect_failed")
            _status.value = TtsEngineStatus(quality = TtsQualityLevel.UNAVAILABLE)
        }
    }

    private fun pickBestEnglishVoice(voices: List<Voice>): Voice? = voices
        .sortedWith(
            compareByDescending<Voice> { it.locale == Locale.US }
                .thenByDescending { it.locale == Locale.UK }
                .thenByDescending { it.quality }
                .thenBy { it.latency }
        )
        .firstOrNull()

    private fun resolvePreferredEngine(): String? {
        return runCatching {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            val services = appContext.packageManager.queryIntentServices(intent, 0)
            services.firstOrNull { it.serviceInfo?.packageName == GOOGLE_TTS_PACKAGE }
                ?.serviceInfo
                ?.packageName
        }.getOrNull()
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
                Timber.i("event=ear_audio_focus_lost change=%d", focusChange)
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
            if (wakeLock.isHeld) {
                wakeLock.release()
            }
        }
    }

    companion object {
        const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        private const val BLUETOOTH_WAKE_PADDING_MILLIS = 300L
        private const val BILINGUAL_GAP_MILLIS = 350L
        private const val TTS_INIT_TIMEOUT_MILLIS = 5_000L
        private const val UTTERANCE_TIMEOUT_MILLIS = 18_000L
        private const val WAKE_LOCK_TIMEOUT_MILLIS = 45_000L
        private const val WAKE_LOCK_TAG = "NotiClaw:EarBriefing"
        private const val TEST_SAMPLE_ENGLISH =
            "NotiClaw ear briefing is ready. You have a new message."
    }
}
