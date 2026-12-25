package dev.ian.noticlaw.ear

import android.content.Context
import android.os.SystemClock
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarBriefingFilter
import dev.ian.noticlaw.domain.ear.EarEnqueueResult
import dev.ian.noticlaw.domain.ear.EarFilterOutcome
import dev.ian.noticlaw.domain.ear.EarKeyPhraseExtractor
import dev.ian.noticlaw.domain.ear.EarLanguageGuard
import dev.ian.noticlaw.domain.ear.EarLearningQuotaDecision
import dev.ian.noticlaw.domain.ear.EarLearningQuotaPolicy
import dev.ian.noticlaw.domain.ear.EarLearningScriptBuilder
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
 * Callback invoked after a learning broadcast is actually spoken through headphones,
 * depositing the heard sentence into the local review corpus with source & date metadata.
 */
fun interface EarSpokenCorpusRecorder {
    suspend fun recordSpoken(
        sourceText: String,
        englishSentence: String,
        keyPhrases: List<String>,
        sourcePackage: String,
        sourceAppName: String?,
        learningSource: String,
        spokenAtMillis: Long
    )
}

/**
 * Orchestrates the non-blocking Ear Learning Broadcast pipeline:
 * trigger guard -> content filter/PII redaction -> daily curated quota & template decay ->
 * rate-limited TTL queue -> redacted cloud/local A2-B1 rewrite or template ->
 * fail-closed route & audio-env re-check -> multi-pass offline TTS playback -> corpus deposition.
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
    private val queue: EarPlaybackQueue = EarPlaybackQueue(),
    private val budgetTracker: EarLearningBudgetTracker = InMemoryEarLearningBudgetTracker(),
    private val spokenCorpusRecorder: EarSpokenCorpusRecorder? = null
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
        val generation = queue.generation
        val key = notification.key
        val config = configStore.config.value
        val trigger = evaluateTrigger(config, verifyRoute = false)
        if (trigger is EarTriggerDecision.Skip) {
            EarPipelineTrace.record(
                stage = EarStage.TRIGGER,
                outcome = EarStageOutcome.SKIP,
                key = key,
                reason = trigger.reason.name,
                detail = "phase=submit package=${notification.packageName}"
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
            EarPipelineTrace.record(
                stage = EarStage.FILTER,
                outcome = EarStageOutcome.SKIP,
                key = key,
                reason = filtered.reason.name,
                detail = "package=${notification.packageName} observation=${notification.observation.status} " +
                    "priority=${decision.priority} groupFilter=${config.filterGroupChats}"
            )
            return EarSubmitResult.Skipped(filtered.reason.name.lowercase())
        }

        val candidate = (filtered as EarFilterOutcome.Accepted).candidate
        EarPipelineTrace.record(
            stage = EarStage.FILTER,
            outcome = EarStageOutcome.PASS,
            key = key,
            detail = "package=${notification.packageName} observation=${notification.observation.status} " +
                "priority=${candidate.priority} hidden=${candidate.contentHidden} " +
                "truncated=${candidate.truncation.isTruncated} charge=${candidate.chargeAlert != null}"
        )

        val quotaDecision = budgetTracker.evaluate(candidate, config)
        if (quotaDecision is EarLearningQuotaDecision.Skip) {
            EarPipelineTrace.record(
                stage = EarStage.QUOTA,
                outcome = EarStageOutcome.SKIP,
                key = key,
                reason = quotaDecision.reason.name,
                detail = "template=${quotaDecision.templateClass.name.lowercase()} " +
                    "spokenToday=${quotaDecision.updatedState.spokenCountToday}/${config.dailyQuotaLimit}"
            )
            return EarSubmitResult.Skipped(quotaDecision.reason.name.lowercase())
        } else if (quotaDecision is EarLearningQuotaDecision.Allow) {
            EarPipelineTrace.record(
                stage = EarStage.QUOTA,
                outcome = EarStageOutcome.PASS,
                key = key,
                reason = if (quotaDecision.bypassedQuotaAsImportant) "important_over_quota" else "within_quota",
                detail = "template=${quotaDecision.templateClass.name.lowercase()}"
            )
        }

        val enqueued = queue.enqueue(candidate, config.maxPerMinute, expectedGeneration = generation)
        return when (enqueued) {
            is EarEnqueueResult.Dropped -> {
                EarPipelineTrace.record(EarStage.QUEUE, EarStageOutcome.SKIP, key, enqueued.reason.name)
                EarSubmitResult.Skipped(enqueued.reason.name.lowercase())
            }
            is EarEnqueueResult.Enqueued -> {
                EarPipelineTrace.record(EarStage.QUEUE, EarStageOutcome.PASS, key, "enqueued")
                scheduleDrain()
                EarSubmitResult.Queued
            }
            is EarEnqueueResult.CoalescedBurst -> {
                EarPipelineTrace.record(EarStage.QUEUE, EarStageOutcome.PASS, key, "coalesced_burst")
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
            try {
                speakQueuedItem(item)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                _isSpeaking.value = false
                Timber.e(failure, "event=ear_item_failed key=%s", item.candidate.notificationKey)
                EarPipelineTrace.record(
                    stage = EarStage.PLAYBACK,
                    outcome = EarStageOutcome.FAIL,
                    key = item.candidate.notificationKey,
                    reason = "exception",
                    detail = failure.javaClass.simpleName
                )
            }
        }
    }

    private suspend fun speakQueuedItem(item: EarQueuedItem) {
        val key = item.candidate.notificationKey
        val initialConfig = configStore.config.value
        val preTranslateTrigger = evaluateTrigger(initialConfig, verifyRoute = false)
        if (preTranslateTrigger is EarTriggerDecision.Skip) {
            // Do not re-queue stale items when media/call/nav/screen-on takes over.
            EarPipelineTrace.record(
                stage = EarStage.TRIGGER,
                outcome = EarStageOutcome.SKIP,
                key = key,
                reason = preTranslateTrigger.reason.name,
                detail = "phase=before_translate"
            )
            return
        }

        val planned = EarBriefingScriptPlanner.prepare(
            item = item,
            translator = translator,
            latestConfigProvider = { configStore.config.value }
        ) ?: return

        // Re-verify headphones (including API 33+ audio route), screen, and audio/video state
        // immediately before speaking so we never leak to speakers or talk over active media.
        if (item.generation != queue.generation) return
        val speakConfig = configStore.config.value
        val preSpeakTrigger = evaluateTrigger(speakConfig, verifyRoute = true)
        if (preSpeakTrigger is EarTriggerDecision.Skip) {
            EarPipelineTrace.record(
                stage = EarStage.PRE_SPEAK,
                outcome = EarStageOutcome.SKIP,
                key = key,
                reason = preSpeakTrigger.reason.name,
                detail = "source=${planned.sourceName}"
            )
            return
        }

        // Re-enforce playback mode right before playback in case user toggled ENGLISH_ONLY
        // between translation completion and audio route verification.
        val finalScript = EarLanguageGuard.enforcePlaybackMode(
            script = planned.script,
            mode = speakConfig.playbackMode
        )
        if (finalScript == null) {
            EarPipelineTrace.record(
                stage = EarStage.PRE_SPEAK,
                outcome = EarStageOutcome.FAIL,
                key = key,
                reason = "blocked_non_english",
                detail = "source=${planned.sourceName} mode=${speakConfig.playbackMode}"
            )
            return
        }

        _isSpeaking.value = true
        try {
            val startedAt = SystemClock.elapsedRealtime()
            val spoken = ttsPlayer.speakBriefing(
                script = finalScript,
                speechRate = speakConfig.speechRate,
                verifyStillAllowed = {
                    evaluateTrigger(configStore.config.value, verifyRoute = true) is EarTriggerDecision.Allow &&
                        item.generation == queue.generation
                }
            )
            val durationMs = SystemClock.elapsedRealtime() - startedAt
            EarPipelineTrace.record(
                stage = EarStage.PLAYBACK,
                outcome = if (spoken) EarStageOutcome.PASS else EarStageOutcome.FAIL,
                key = key,
                reason = if (spoken) "spoken" else "not_spoken",
                detail = "source=${planned.sourceName} learning=${finalScript.isLearningMode} " +
                    "passes=${finalScript.effectiveSegments(speakConfig.speechRate).size} " +
                    "engine=${speakConfig.ttsEngine} mode=${speakConfig.playbackMode} durationMs=$durationMs"
            )
            if (spoken) {
                val templateClass = EarLearningQuotaPolicy.classifyTemplate(item.candidate)
                budgetTracker.recordSpoken(templateClass)
                if (planned.shouldDepositToReviewCorpus) {
                    val recorder = spokenCorpusRecorder
                    if (recorder != null) {
                        runCatching {
                            recorder.recordSpoken(
                                sourceText = item.candidate.sanitizedText,
                                englishSentence = finalScript.englishSpeech,
                                keyPhrases = finalScript.keyPhrases,
                                sourcePackage = item.candidate.packageName,
                                sourceAppName = item.candidate.appName,
                                learningSource = planned.sourceName,
                                spokenAtMillis = System.currentTimeMillis()
                            )
                        }.onFailure {
                            Timber.w(it, "event=ear_learning_corpus_deposit_failed")
                        }
                    }
                }
            }
        } finally {
            _isSpeaking.value = false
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
    val sourceName: String,
    val shouldDepositToReviewCorpus: Boolean = true
)

/**
 * Pure coordination helper that translates/rewrites a queued item, handles unavailable-translation
 * fallbacks without ever leaking Chinese or going silent, builds the multi-pass learning script
 * (normal -> pause -> slow -> key phrases), and applies [EarLanguageGuard.enforcePlaybackMode].
 */
internal object EarBriefingScriptPlanner {

    suspend fun prepare(
        item: EarQueuedItem,
        translator: EarTranslator,
        latestConfigProvider: () -> EarBriefingConfig
    ): PlannedBriefingScript? {
        val initialConfig = latestConfigProvider()
        val englishText: String
        val keyPhrases: List<String>
        val isDeterministicAlert: Boolean
        val hasBuiltInLeadIn: Boolean
        val sourceName: String
        var suppressChineseHint = item.burstSummaryEnglish != null
        var depositToCorpus = true

        if (item.burstSummaryEnglish != null) {
            englishText = item.burstSummaryEnglish
            keyPhrases = EarKeyPhraseExtractor.extract(item.burstSummaryEnglish)
            isDeterministicAlert = true
            hasBuiltInLeadIn = true
            sourceName = "L0_BURST_SUMMARY"
            depositToCorpus = false
            EarPipelineTrace.record(
                stage = EarStage.TRANSLATE,
                outcome = EarStageOutcome.PASS,
                key = item.candidate.notificationKey,
                reason = sourceName
            )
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
                    keyPhrases = outcome.result.keyPhrases
                    isDeterministicAlert = outcome.result.isDeterministicAlert
                    hasBuiltInLeadIn = outcome.result.hasBuiltInLeadIn
                    sourceName = outcome.result.source.name
                    depositToCorpus = outcome.result.source != TranslationSource.L0_HIDDEN_CONTENT_NOTICE
                    val degraded = outcome.result.source == TranslationSource.L0_TRUNCATED_FALLBACK
                    EarPipelineTrace.record(
                        stage = EarStage.TRANSLATE,
                        outcome = if (degraded) EarStageOutcome.FALLBACK else EarStageOutcome.PASS,
                        key = item.candidate.notificationKey,
                        reason = outcome.result.source.name
                    )
                }
                is EarTranslationOutcome.Unavailable -> {
                    // Never go silent and never fall back to the Chinese original: speak a
                    // deterministic A2-B1 learning template (or unavailable notice in classic mode).
                    val latest = latestConfigProvider()
                    if (latest.learningModeEnabled) {
                        val fallback = EarTemplateFormatter.formatLearningFallback(item.candidate)
                        englishText = fallback.sentence
                        keyPhrases = fallback.keyPhrases
                        sourceName = TranslationSource.L0_LEARNING_TEMPLATE.name
                    } else {
                        englishText = EarTemplateFormatter.formatTranslationUnavailableNotice(
                            packageName = item.candidate.packageName,
                            appLabel = item.candidate.appName,
                            sender = item.candidate.sender,
                            isHighPriority = item.candidate.priority == Priority.HIGH
                        )
                        keyPhrases = emptyList()
                        sourceName = "L0_TRANSLATION_UNAVAILABLE_NOTICE"
                    }
                    isDeterministicAlert = false
                    hasBuiltInLeadIn = true
                    suppressChineseHint = true
                    EarPipelineTrace.record(
                        stage = EarStage.TRANSLATE,
                        outcome = EarStageOutcome.FALLBACK,
                        key = item.candidate.notificationKey,
                        reason = outcome.reason.name,
                        detail = "template=${sourceName.lowercase()} priority=${item.candidate.priority} " +
                            "mode=${latest.playbackMode}"
                    )
                }
            }
        }

        // Re-read config after async translation so switching to ENGLISH_ONLY mid-flight takes effect immediately.
        val latestConfig = latestConfigProvider()
        val assembled = if (latestConfig.learningModeEnabled) {
            val cleanedSentence = EarTemplateFormatter.clampWords(
                englishText.trim(),
                EarTemplateFormatter.MAX_LEARNING_SPOKEN_WORDS
            ).let { s ->
                if (s.isNotEmpty() && s.last() !in setOf('.', '!', '?')) "$s." else s
            }
            val briefZh = if (!suppressChineseHint && latestConfig.playbackMode == dev.ian.noticlaw.domain.ear.EarPlaybackMode.ENGLISH_THEN_BRIEF_ZH) {
                item.candidate.briefChineseSummary?.trim()?.take(24)
            } else {
                null
            }
            EarLearningScriptBuilder.build(
                englishSpeech = cleanedSentence,
                chineseHintSpeech = briefZh,
                keyPhrases = keyPhrases,
                config = latestConfig
            )
        } else {
            EarTemplateFormatter.assembleScript(
                englishBody = englishText,
                chineseSummary = if (suppressChineseHint) null else item.candidate.briefChineseSummary,
                mode = latestConfig.playbackMode,
                packageName = item.candidate.packageName,
                appLabel = item.candidate.appName,
                sender = item.candidate.sender,
                isDeterministicAlert = isDeterministicAlert,
                hasBuiltInLeadIn = hasBuiltInLeadIn
            )
        }

        val safeScript = EarLanguageGuard.enforcePlaybackMode(
            script = assembled,
            mode = latestConfig.playbackMode
        )
        if (safeScript == null) {
            EarPipelineTrace.record(
                stage = EarStage.TRANSLATE,
                outcome = EarStageOutcome.FAIL,
                key = item.candidate.notificationKey,
                reason = "blocked_non_english",
                detail = "source=$sourceName mode=${latestConfig.playbackMode}"
            )
            return null
        }
        return PlannedBriefingScript(
            script = safeScript,
            sourceName = sourceName,
            shouldDepositToReviewCorpus = depositToCorpus
        )
    }
}
