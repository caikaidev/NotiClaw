package dev.ian.noticlaw.ear

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKittenModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Minimal abstraction over native [OfflineTts] so idle-release, memory-trim release,
 * chunked streaming, and immediate cancellation can be unit-tested on the JVM.
 */
interface NativeTtsSession {
    val sampleRate: Int
    fun generateWithCallback(
        text: String,
        sid: Int,
        speed: Float,
        onChunk: (FloatArray) -> Boolean
    )

    fun release()
}

interface NativeTtsSessionFactory {
    fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession
}

class SherpaNativeTtsSessionFactory : NativeTtsSessionFactory {
    override fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession {
        val spec = resolved.spec
        val (modelPath, voicesPath, tokensPath, lexiconPath, assetManager) = when (resolved) {
            is ResolvedTtsModel.AssetPack -> Tuple5(
                resolved.modelAssetPath,
                resolved.voicesAssetPath,
                resolved.tokensAssetPath,
                resolved.lexiconAssetPath,
                resolved.assetManager
            )
            is ResolvedTtsModel.LocalFiles -> Tuple5(
                resolved.modelFile.absolutePath,
                resolved.voicesFile.absolutePath,
                resolved.tokensFile.absolutePath,
                resolved.lexiconFile.absolutePath,
                null
            )
        }

        val modelConfig = if (spec.usesKittenConfig) {
            OfflineTtsModelConfig(
                kitten = OfflineTtsKittenModelConfig(
                    model = modelPath,
                    voices = voicesPath,
                    tokens = tokensPath,
                    lexicon = lexiconPath
                ),
                numThreads = numThreads,
                debug = false,
                provider = "cpu"
            )
        } else {
            OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = modelPath,
                    voices = voicesPath,
                    tokens = tokensPath,
                    lexicon = lexiconPath,
                    lang = "en"
                ),
                numThreads = numThreads,
                debug = false,
                provider = "cpu"
            )
        }

        val config = OfflineTtsConfig(
            model = modelConfig,
            maxNumSentences = 1,
            silenceScale = 0.2f
        )
        val offlineTts = OfflineTts(assetManager = assetManager, config = config)
        return object : NativeTtsSession {
            override val sampleRate: Int = offlineTts.sampleRate()

            override fun generateWithCallback(
                text: String,
                sid: Int,
                speed: Float,
                onChunk: (FloatArray) -> Boolean
            ) {
                offlineTts.generateWithCallback(
                    text = text,
                    sid = sid,
                    speed = speed
                ) { samples ->
                    if (onChunk(samples)) 1 else 0
                }
            }

            override fun release() {
                runCatching { offlineTts.free() }
            }
        }
    }

    private data class Tuple5<A, B, C, D, E>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
        val fifth: E
    )
}

data class SherpaSynthSegment(
    val chunks: List<String>,
    val speed: Float,
    val pauseAfterMillis: Long = 0L
)

/**
 * Manages the native sherpa-onnx TTS session lifecycle with strict memory governance:
 * - Lazy loads the active tier on demand (never competes with 2.57GB `.litertlm` at startup).
 * - Automatically releases the native session after tier-specific idle timeout (3m Light / 2m Flagship).
 * - Releases immediately on [release] (called first in `Application.onTrimMemory` to protect the LLM).
 * - Streams synthesized PCM chunks via [generateWithCallback] and aborts immediately when cancelled.
 */
class SherpaOnnxTtsEngine(
    private val scope: CoroutineScope,
    private val sessionFactory: NativeTtsSessionFactory = SherpaNativeTtsSessionFactory(),
    private val numThreads: Int = EarTtsCatalog.DEFAULT_NUM_THREADS,
    private val idleTimeoutOverrideMillis: Long? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val engineMutex = Mutex()
    private val abortFlag = AtomicBoolean(false)
    private val usageEpoch = AtomicLong(0L)

    @Volatile
    private var loadedPackId: String? = null

    @Volatile
    private var loadedTier: TtsModelTier? = null

    @Volatile
    private var activeSession: NativeTtsSession? = null

    @Volatile
    private var idleReleaseJob: Job? = null

    val isLoaded: Boolean
        get() = activeSession != null

    val currentLoadedTier: TtsModelTier?
        get() = loadedTier

    fun requestAbort() {
        abortFlag.set(true)
    }

    /**
     * Synthesizes [chunks] sequentially via sherpa-onnx streaming callbacks, invoking
     * [onSessionReady] once sample rate is known and [onPcmChunk] as each PCM buffer arrives.
     *
     * Returns synthesis latency metrics on success, or null if aborted before producing audio.
     */
    suspend fun synthesizeChunksStreaming(
        resolved: ResolvedTtsModel,
        chunks: List<String>,
        speakerId: Int,
        speed: Float,
        shouldContinue: () -> Boolean,
        onSessionReady: (sampleRate: Int) -> Boolean,
        onPcmChunk: (FloatArray) -> Boolean
    ): TtsSynthesisMetrics? = synthesizeSegmentsStreaming(
        resolved = resolved,
        segments = if (chunks.isEmpty()) emptyList() else listOf(SherpaSynthSegment(chunks = chunks, speed = speed)),
        speakerId = speakerId,
        shouldContinue = shouldContinue,
        onSessionReady = onSessionReady,
        onPcmChunk = onPcmChunk
    )

    /**
     * Synthesizes multi-pass learning segments (e.g. normal speed -> pause -> slow speed ->
     * key phrases) in a single continuous PCM AudioTrack stream, writing zero-PCM silence
     * pauses between segments so Bluetooth audio stays seamless while still aborting in <10ms.
     */
    suspend fun synthesizeSegmentsStreaming(
        resolved: ResolvedTtsModel,
        segments: List<SherpaSynthSegment>,
        speakerId: Int,
        shouldContinue: () -> Boolean,
        onSessionReady: (sampleRate: Int) -> Boolean,
        onPcmChunk: (FloatArray) -> Boolean
    ): TtsSynthesisMetrics? = withContext(workDispatcher) {
        val validSegments = segments.filter { it.chunks.isNotEmpty() }
        if (validSegments.isEmpty()) return@withContext null
        abortFlag.set(false)
        cancelIdleTimer()

        engineMutex.withLock {
            val coldLoadStart = nowMillis()
            val session = ensureSessionLocked(resolved)
            val coldLoadMillis = if (wasColdLoad) (nowMillis() - coldLoadStart) else 0L
            val sampleRate = session.sampleRate

            if (abortFlag.get() || !shouldContinue()) {
                scheduleIdleRelease(resolved.spec.idleReleaseMillis)
                return@withLock null
            }

            if (!onSessionReady(sampleRate)) {
                scheduleIdleRelease(resolved.spec.idleReleaseMillis)
                return@withLock null
            }

            val synthStart = nowMillis()
            var firstChunkAt: Long? = null
            var playbackWriteMillis = 0L
            var totalSamples = 0L
            var chunkCallbacks = 0
            var completedAll = true

            for (segment in validSegments) {
                if (abortFlag.get() || !shouldContinue()) {
                    completedAll = false
                    break
                }
                for (chunk in segment.chunks) {
                    if (abortFlag.get() || !shouldContinue()) {
                        completedAll = false
                        break
                    }
                    session.generateWithCallback(
                        text = chunk,
                        sid = speakerId,
                        speed = segment.speed
                    ) { samples ->
                        if (abortFlag.get() || !shouldContinue()) {
                            completedAll = false
                            false
                        } else if (samples.isEmpty()) {
                            true
                        } else {
                            val callbackNow = nowMillis()
                            if (firstChunkAt == null) {
                                firstChunkAt = callbackNow
                            }
                            chunkCallbacks++
                            totalSamples += samples.size
                            val keepGoing = onPcmChunk(samples)
                            playbackWriteMillis += (nowMillis() - callbackNow).coerceAtLeast(0L)
                            if (!keepGoing) {
                                completedAll = false
                            }
                            keepGoing
                        }
                    }
                    if (!completedAll) break
                }
                if (!completedAll) break

                if (segment.pauseAfterMillis > 0L && sampleRate > 0) {
                    val silenceSamples = ((sampleRate.toLong() * segment.pauseAfterMillis) / 1000L).toInt()
                    if (silenceSamples > 0) {
                        val silenceStart = nowMillis()
                        val keepGoing = onPcmChunk(FloatArray(silenceSamples))
                        playbackWriteMillis += (nowMillis() - silenceStart).coerceAtLeast(0L)
                        totalSamples += silenceSamples
                        if (!keepGoing || abortFlag.get() || !shouldContinue()) {
                            completedAll = false
                            break
                        }
                    }
                }
            }

            val wallMillis = (nowMillis() - synthStart).coerceAtLeast(1L)
            val pureSynthMillis = (wallMillis - playbackWriteMillis).coerceAtLeast(1L)
            val ttfaMillis = firstChunkAt?.let { (it - synthStart).coerceAtLeast(0L) } ?: pureSynthMillis
            val audioDurationMillis = if (sampleRate > 0) {
                (totalSamples * 1000L) / sampleRate
            } else {
                0L
            }

            scheduleIdleRelease(resolved.spec.idleReleaseMillis)

            if (totalSamples == 0L || !completedAll) {
                return@withLock null
            }

            val metrics = TtsSynthesisMetrics(
                engineLabel = resolved.spec.displayName,
                tier = resolved.spec.tier,
                coldLoadMillis = coldLoadMillis,
                ttfaMillis = ttfaMillis,
                totalSynthesisMillis = pureSynthMillis,
                audioDurationMillis = audioDurationMillis,
                chunkCount = chunkCallbacks,
                sampleRate = sampleRate
            )
            Timber.i(
                "event=ear_sherpa_synth_done pack=%s segments=%d coldMs=%d ttfaMs=%d synthMs=%d wallMs=%d audioMs=%d rtf=%.2f chunks=%d sr=%d",
                resolved.spec.packId,
                validSegments.size,
                metrics.coldLoadMillis,
                metrics.ttfaMillis,
                metrics.totalSynthesisMillis,
                wallMillis,
                metrics.audioDurationMillis,
                metrics.rtf,
                metrics.chunkCount,
                metrics.sampleRate
            )
            metrics
        }
    }

    /**
     * Immediately releases native sherpa-onnx memory.
     * Invoked on memory pressure (`onTrimMemory` before releasing the 2.57GB LLM),
     * idle timeout, pack deletion, or shutdown.
     */
    suspend fun release(reason: String) {
        abortFlag.set(true)
        cancelIdleTimer()
        engineMutex.withLock {
            releaseLocked(reason)
        }
    }

    fun releaseAsync(reason: String) {
        abortFlag.set(true)
        cancelIdleTimer()
        scope.launch {
            runCatching { release(reason) }
                .onFailure { Timber.w(it, "event=ear_sherpa_release_failed reason=%s", reason) }
        }
    }

    @Volatile
    private var wasColdLoad: Boolean = false

    private fun ensureSessionLocked(resolved: ResolvedTtsModel): NativeTtsSession {
        val existing = activeSession
        if (existing != null && loadedPackId == resolved.spec.packId) {
            wasColdLoad = false
            return existing
        }
        if (existing != null) {
            releaseLocked("tier_switch")
        }
        wasColdLoad = true
        val created = sessionFactory.create(resolved, numThreads)
        activeSession = created
        loadedPackId = resolved.spec.packId
        loadedTier = resolved.spec.tier
        Timber.i(
            "event=ear_sherpa_loaded pack=%s source=%s threads=%d sr=%d",
            resolved.spec.packId,
            resolved.sourceLabel,
            numThreads,
            created.sampleRate
        )
        return created
    }

    private fun releaseLocked(reason: String) {
        val existing = activeSession ?: return
        val pack = loadedPackId ?: "unknown"
        activeSession = null
        loadedPackId = null
        loadedTier = null
        runCatching { existing.release() }
        Timber.i("event=ear_sherpa_released pack=%s reason=%s", pack, reason)
    }

    private fun cancelIdleTimer() {
        usageEpoch.incrementAndGet()
        idleReleaseJob?.cancel()
        idleReleaseJob = null
    }

    private fun scheduleIdleRelease(defaultDelayMillis: Long) {
        val delayMillis = idleTimeoutOverrideMillis ?: defaultDelayMillis
        if (delayMillis <= 0L) return
        val epoch = usageEpoch.incrementAndGet()
        idleReleaseJob?.cancel()
        idleReleaseJob = scope.launch {
            try {
                delay(delayMillis)
                engineMutex.withLock {
                    if (usageEpoch.get() == epoch && activeSession != null) {
                        releaseLocked("idle_timeout")
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            }
        }
    }
}
