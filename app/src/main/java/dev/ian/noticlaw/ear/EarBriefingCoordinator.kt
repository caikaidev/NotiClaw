package dev.ian.noticlaw.ear

import android.content.Context
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarBriefingFilter
import dev.ian.noticlaw.domain.ear.EarEnqueueResult
import dev.ian.noticlaw.domain.ear.EarFilterOutcome
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarPlaybackQueue
import dev.ian.noticlaw.domain.ear.EarQueuedItem
import dev.ian.noticlaw.domain.ear.EarTemplateFormatter
import dev.ian.noticlaw.domain.ear.EarTriggerDecision
import dev.ian.noticlaw.domain.ear.EarTriggerEvaluator
import dev.ian.noticlaw.domain.ear.SpokenBriefingScript
import dev.ian.noticlaw.domain.message.ChargeRules
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.forward.DeviceStateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

sealed interface EarSubmitResult {
    data object Queued : EarSubmitResult
    data object CoalescedBurst : EarSubmitResult
    data class Skipped(val reason: String) : EarSubmitResult
}

/**
 * Orchestrates the non-blocking Ear Briefing pipeline:
 * trigger guard -> content filter/PII redaction -> rate-limited TTL queue ->
 * tiered translation -> fail-closed route & audio-env re-check -> offline TTS playback.
 */
class EarBriefingCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val configStore: EarConfigStore,
    private val headphoneMonitor: HeadphoneStateMonitor,
    private val audioGuard: AudioEnvironmentGuard,
    private val deviceStateChecker: DeviceStateChecker,
    private val translator: EarTranslator,
    private val ttsPlayer: EarSpeechPlayer,
    private val chargeRulesProvider: () -> ChargeRules,
    private val onPluginEnabledSync: (Boolean) -> Unit = {},
    private val queue: EarPlaybackQueue = EarPlaybackQueue()
) {
    private val drainMutex = Mutex()
    private var drainJob: Job? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    init {
        headphoneMonitor.addDisconnectListener {
            stopImmediate("headphone_disconnected")
        }
    }

    fun startMonitoring() {
        headphoneMonitor.start()
        if (configStore.config.value.enabled) {
            ttsPlayer.ensureInitialized()
        }
    }

    fun setEnabledFromUser(enabled: Boolean) {
        configStore.setEnabled(enabled)
        onPluginEnabledSync(enabled)
        if (enabled) {
            headphoneMonitor.start()
            ttsPlayer.ensureInitialized()
            EarPlaybackService.sync(context, true)
        } else {
            stopImmediate("disabled_by_user")
            EarPlaybackService.sync(context, false)
        }
    }

    fun stopImmediate(reason: String) {
        queue.clear()
        ttsPlayer.stop()
        _isSpeaking.value = false
        Timber.i("event=ear_stopped reason=%s", reason)
    }

    /**
     * Fast, non-blocking entry point invoked from [dev.ian.noticlaw.plugin.EarBriefingSinkPlugin].
     * Never blocks waiting for translation or TTS.
     */
    fun submit(
        notification: NormalizedNotification,
        decision: NotificationDecision
    ): EarSubmitResult {
        val config = configStore.config.value
        val trigger = evaluateTrigger(config, verifyRoute = false)
        if (trigger is EarTriggerDecision.Skip) {
            Timber.d(
                "event=ear_skipped_trigger key=%s reason=%s",
                notification.key,
                trigger.reason
            )
            return EarSubmitResult.Skipped(trigger.reason.name.lowercase())
        }

        val filtered = EarBriefingFilter.filter(
            notification = notification,
            decision = decision,
            config = config,
            chargeRules = chargeRulesProvider()
        )
        if (filtered is EarFilterOutcome.Rejected) {
            Timber.d(
                "event=ear_skipped_filter key=%s reason=%s",
                notification.key,
                filtered.reason
            )
            return EarSubmitResult.Skipped(filtered.reason.name.lowercase())
        }

        val candidate = (filtered as EarFilterOutcome.Accepted).candidate
        return when (val enqueued = queue.enqueue(candidate, maxPerMinute = config.maxPerMinute)) {
            is EarEnqueueResult.Dropped -> {
                Timber.d(
                    "event=ear_dropped_queue key=%s reason=%s",
                    notification.key,
                    enqueued.reason
                )
                EarSubmitResult.Skipped(enqueued.reason.name.lowercase())
            }
            is EarEnqueueResult.Enqueued -> {
                scheduleDrain()
                EarSubmitResult.Queued
            }
            is EarEnqueueResult.CoalescedBurst -> {
                scheduleDrain()
                EarSubmitResult.CoalescedBurst
            }
        }
    }

    private fun scheduleDrain() {
        if (drainJob?.isActive == true) return
        drainJob = scope.launch {
            drainMutex.withLock {
                drainQueue()
            }
        }
    }

    private suspend fun drainQueue() {
        while (true) {
            val item = queue.pollNextValid() ?: break
            val initialConfig = configStore.config.value
            val preTranslateTrigger = evaluateTrigger(initialConfig, verifyRoute = false)
            if (preTranslateTrigger is EarTriggerDecision.Skip) {
                Timber.d(
                    "event=ear_discarded_before_translate key=%s reason=%s",
                    item.candidate.notificationKey,
                    preTranslateTrigger.reason
                )
                // Do not re-queue stale items when media/call/nav/screen-on takes over.
                continue
            }

            val planned = EarBriefingScriptPlanner.prepare(
                item = item,
                translator = translator,
                latestConfigProvider = { configStore.config.value }
            ) ?: continue

            // Re-verify headphones (including API 33+ audio route), screen, and audio/video state
            // immediately before speaking so we never leak to speakers or talk over active media.
            val speakConfig = configStore.config.value
            val preSpeakTrigger = evaluateTrigger(speakConfig, verifyRoute = true)
            if (preSpeakTrigger is EarTriggerDecision.Skip) {
                Timber.i(
                    "event=ear_discarded_before_speak key=%s reason=%s",
                    item.candidate.notificationKey,
                    preSpeakTrigger.reason
                )
                continue
            }

            // Re-enforce playback mode right before playback in case user toggled ENGLISH_ONLY
            // between translation completion and audio route verification.
            val finalScript = EarLanguageGuard.enforcePlaybackMode(
                script = planned.script,
                mode = speakConfig.playbackMode
            )
            if (finalScript == null) {
                Timber.w(
                    "event=ear_blocked_non_english_speech key=%s source=%s mode=%s",
                    item.candidate.notificationKey,
                    planned.sourceName,
                    speakConfig.playbackMode
                )
                continue
            }

            _isSpeaking.value = true
            try {
                val spoken = ttsPlayer.speakBriefing(
                    script = finalScript,
                    speechRate = speakConfig.speechRate,
                    verifyStillAllowed = {
                        evaluateTrigger(configStore.config.value, verifyRoute = true) is EarTriggerDecision.Allow
                    }
                )
                Timber.i(
                    "event=ear_briefing_finished key=%s spoken=%s source=%s mode=%s",
                    item.candidate.notificationKey,
                    spoken,
                    planned.sourceName,
                    speakConfig.playbackMode
                )
            } finally {
                _isSpeaking.value = false
            }
        }
    }

    private fun evaluateTrigger(
        config: EarBriefingConfig,
        verifyRoute: Boolean
    ): EarTriggerDecision {
        val headsetState = if (verifyRoute) {
            headphoneMonitor.verifyCurrentRoute(
                speechAttributes = ttsPlayer.speechAudioAttributes,
                trustedBluetoothNames = config.trustedBluetoothDevices
            )
        } else {
            headphoneMonitor.refreshSnapshot()
        }
        val audioEnv = audioGuard.check(isSelfSpeaking = ttsPlayer.isSpeaking)
        return EarTriggerEvaluator.evaluate(
            config = config,
            headphoneState = headsetState,
            isLockedOrScreenOff = deviceStateChecker.isLockedOrScreenOff(),
            audioEnvironment = audioEnv
        )
    }
}

internal data class PlannedBriefingScript(
    val script: SpokenBriefingScript,
    val sourceName: String
)

/**
 * Pure coordination helper that translates a queued item, handles unavailable-translation
 * fallbacks without ever leaking Chinese in English-only mode, re-reads the latest playback
 * mode after async translation, and applies [EarLanguageGuard.enforcePlaybackMode].
 */
internal object EarBriefingScriptPlanner {

    suspend fun prepare(
        item: EarQueuedItem,
        translator: EarTranslator,
        latestConfigProvider: () -> EarBriefingConfig
    ): PlannedBriefingScript? {
        val initialConfig = latestConfigProvider()
        val englishText: String
        val isDeterministicAlert: Boolean
        val hasBuiltInLeadIn: Boolean
        val sourceName: String
        var suppressChineseHint = item.burstSummaryEnglish != null

        if (item.burstSummaryEnglish != null) {
            englishText = item.burstSummaryEnglish
            isDeterministicAlert = true
            hasBuiltInLeadIn = true
            sourceName = "L0_BURST_SUMMARY"
        } else {
            val outcome = try {
                translator.translateWithOutcome(item.candidate, initialConfig)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                Timber.w(failure, "event=ear_translate_error key=%s", item.candidate.notificationKey)
                EarTranslationOutcome.Unavailable(TranslationUnavailableReason.LOCAL_INFERENCE_FAILED)
            }

            when (outcome) {
                is EarTranslationOutcome.Translated -> {
                    englishText = outcome.result.englishText
                    isDeterministicAlert = outcome.result.isDeterministicAlert
                    hasBuiltInLeadIn = outcome.result.hasBuiltInLeadIn
                    sourceName = outcome.result.source.name
                }
                is EarTranslationOutcome.Unavailable -> {
                    val latestMode = latestConfigProvider().playbackMode
                    if (item.candidate.priority == Priority.HIGH) {
                        englishText = EarTemplateFormatter.formatTranslationUnavailableNotice(
                            packageName = item.candidate.packageName,
                            appLabel = item.candidate.appName,
                            sender = item.candidate.sender,
                            isHighPriority = true
                        )
                        isDeterministicAlert = false
                        hasBuiltInLeadIn = true
                        suppressChineseHint = true
                        sourceName = "L0_TRANSLATION_UNAVAILABLE_NOTICE"
                        Timber.i(
                            "event=ear_translation_unavailable_template key=%s reason=%s mode=%s",
                            item.candidate.notificationKey,
                            outcome.reason,
                            latestMode
                        )
                    } else {
                        Timber.i(
                            "event=ear_skipped_translation_unavailable key=%s reason=%s mode=%s",
                            item.candidate.notificationKey,
                            outcome.reason,
                            latestMode
                        )
                        return null
                    }
                }
            }
        }

        // Re-read config after async translation so switching to ENGLISH_ONLY mid-flight takes effect immediately.
        val latestConfig = latestConfigProvider()
        val assembled = EarTemplateFormatter.assembleScript(
            englishBody = englishText,
            chineseSummary = if (suppressChineseHint) null else item.candidate.briefChineseSummary,
            mode = latestConfig.playbackMode,
            packageName = item.candidate.packageName,
            appLabel = item.candidate.appName,
            sender = item.candidate.sender,
            isDeterministicAlert = isDeterministicAlert,
            hasBuiltInLeadIn = hasBuiltInLeadIn
        )
        val safeScript = EarLanguageGuard.enforcePlaybackMode(
            script = assembled,
            mode = latestConfig.playbackMode
        )
        if (safeScript == null) {
            Timber.w(
                "event=ear_blocked_non_english_speech key=%s source=%s mode=%s",
                item.candidate.notificationKey,
                sourceName,
                latestConfig.playbackMode
            )
            return null
        }
        return PlannedBriefingScript(
            script = safeScript,
            sourceName = sourceName
        )
    }
}
