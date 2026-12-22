package dev.ian.noticlaw.ear

import android.content.Context
import android.net.Uri
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsLexiconSpec
import dev.ian.noticlaw.domain.ear.TtsModelPackSpec
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

sealed interface TtsPackInstallState {
    data object NotInstalled : TtsPackInstallState

    data class Downloading(
        val phase: TtsDownloadPhase = TtsDownloadPhase.DOWNLOADING,
        val progress: Float,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long = 0L,
        val retryAttempt: Int = 0,
        val maxRetryAttempts: Int = 0,
        val isResuming: Boolean = false
    ) : TtsPackInstallState

    data class Paused(
        val progress: Float,
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val cancelledByUser: Boolean = false
    ) : TtsPackInstallState

    data object Verifying : TtsPackInstallState

    data class Ready(
        val sourceLabel: String,
        val sizeBytes: Long,
        val verifiedSha256: String
    ) : TtsPackInstallState

    data class Error(
        val reason: String,
        val failureKind: TtsDownloadFailureKind = TtsDownloadFailureKind.UNKNOWN,
        val bytesDownloaded: Long = 0L,
        val totalBytes: Long = 0L,
        val progress: Float = 0f,
        val canResume: Boolean = false
    ) : TtsPackInstallState
}

/**
 * Manages on-device sherpa-onnx TTS voice packs (Lightweight KittenTTS Nano & Flagship Kokoro-82M)
 * and the shared Apache-2.0 US English lexicon.
 *
 * Security & integrity invariants:
 * - Prefers Asset Pack / bundled assets when available (zero INTERNET permission needed).
 * - Downloads use HTTPS only, support HTTP Range resume with persistent `.part` files,
 *   fall back to full download when the server does not support Range, and verify exact
 *   pinned SHA-256 digests before extraction.
 * - Archive extraction strips `espeak-ng-data/`, blocks path traversal (zip-slip), and activates
 *   atomically only after all required files pass verification and a manifest SHA-256 is written.
 * - Missing or corrupted files never crash: [resolveVerifiedModel] returns null so playback
 *   degrades cleanly to offline Android system TTS.
 */
class TtsModelManager internal constructor(
    context: Context,
    private val assetSource: TtsModelAssetSource,
    private val modelsRootDir: File,
    private val httpClient: OkHttpClient,
    private val downloadScope: CoroutineScope,
    private val packSpecProvider: (TtsModelTier) -> TtsModelPackSpec,
    private val lexiconSpec: TtsLexiconSpec,
    private val downloader: ResumableFileDownloader,
    private val ioDispatcher: CoroutineDispatcher
) {
    constructor(
        context: Context,
        assetSource: TtsModelAssetSource = AndroidAssetManagerTtsSource(context),
        modelsRootDir: File = File(context.applicationContext.filesDir, ROOT_DIR_NAME),
        httpClient: OkHttpClient = defaultDownloadClient(),
        downloadScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    ) : this(
        context = context,
        assetSource = assetSource,
        modelsRootDir = modelsRootDir,
        httpClient = httpClient,
        downloadScope = downloadScope,
        packSpecProvider = EarTtsCatalog::specFor,
        lexiconSpec = EarTtsCatalog.US_ENGLISH_LEXICON,
        downloader = ResumableFileDownloader(httpClient = httpClient),
        ioDispatcher = Dispatchers.IO
    )

    private class ActiveDownload(
        val cancellation: DownloadCancellationController,
        @Volatile var job: Job? = null
    )

    private data class PersistedPartialProgress(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val hasResumableData: Boolean
    ) {
        val progress: Float
            get() = computeProgressRatio(bytesDownloaded, totalBytes)
    }

    private val appContext = context.applicationContext
    private val sharedDir = File(modelsRootDir, EarTtsCatalog.SHARED_ASSET_DIR)
    private val lexiconMutex = Mutex()
    private val tierMutexes = TtsModelTier.entries.associateWith { Mutex() }
    private val activeDownloads = ConcurrentHashMap<TtsModelTier, ActiveDownload>()

    @Volatile
    private var cachedLexiconReady: Boolean = false

    private val _packStates = MutableStateFlow(scanAllPacks())
    val packStates: StateFlow<Map<TtsModelTier, TtsPackInstallState>> = _packStates.asStateFlow()

    val isPlayAssetDeliveryIntegrated: Boolean
        get() = assetSource.isPlayAssetDeliveryIntegrated()

    fun refreshStates() {
        cachedLexiconReady = isSharedLexiconReadyReadOnly()
        val current = _packStates.value
        val updated = TtsModelTier.entries.associateWith { tier ->
            val existing = current[tier]
            if (activeDownloads.containsKey(tier) || existing is TtsPackInstallState.Downloading || existing is TtsPackInstallState.Verifying) {
                existing ?: scanTier(tier, cachedLexiconReady)
            } else {
                val scanned = scanTier(tier, cachedLexiconReady)
                when {
                    scanned is TtsPackInstallState.Ready -> scanned
                    existing is TtsPackInstallState.Error -> {
                        val partial = inspectPersistedPartial(packSpecProvider(tier), cachedLexiconReady)
                        existing.copy(
                            bytesDownloaded = partial.bytesDownloaded,
                            totalBytes = partial.totalBytes,
                            progress = partial.progress,
                            canResume = partial.hasResumableData
                        )
                    }
                    else -> scanned
                }
            }
        }
        _packStates.value = updated
    }

    /**
     * Resolves a verified model for [tier], returning null if missing or corrupted.
     * Safe to invoke on background threads; never throws.
     */
    fun resolveVerifiedModel(tier: TtsModelTier): ResolvedTtsModel? {
        val spec = packSpecProvider(tier)
        // 1. Prefer bundled / Play Asset Delivery install-time pack (zero copy, zero INTERNET).
        runCatching { assetSource.resolveBundledPack(spec) }
            .onFailure { Timber.w(it, "event=tts_asset_resolve_failed pack=%s", spec.packId) }
            .getOrNull()
            ?.let { return it }

        // 2. Fall back to verified app-private storage.
        return resolveLocalPack(spec)
    }

    /**
     * Starts or resumes a voice pack download asynchronously on [downloadScope].
     *
     * Transitions [packStates] synchronously to [TtsPackInstallState.Downloading]
     * ([TtsDownloadPhase.CONNECTING] or [TtsDownloadPhase.RESUMING]) BEFORE returning so UI
     * receives instant feedback on tap with zero silent waiting.
     */
    fun startDownload(tier: TtsModelTier): Job {
        val existing = activeDownloads[tier]
        if (existing != null && existing.job?.isActive == true) {
            return existing.job!!
        }

        val controller = DownloadCancellationController()
        val handle = ActiveDownload(controller)
        val prior = activeDownloads.putIfAbsent(tier, handle)
        if (prior != null && prior.job?.isActive == true) {
            return prior.job!!
        }
        if (prior != null) {
            activeDownloads[tier] = handle
        }

        emitImmediateConnectingState(tier)

        val job = downloadScope.launch(ioDispatcher) {
            try {
                executeDownload(tier, handle)
            } finally {
                activeDownloads.remove(tier, handle)
            }
        }
        handle.job = job
        return job
    }

    /**
     * Pauses an active download for [tier], cancelling the in-flight socket immediately
     * while preserving `.part` files on disk for later HTTP Range resume.
     */
    fun pauseDownload(tier: TtsModelTier) {
        val handle = activeDownloads[tier] ?: return
        handle.cancellation.stop(DownloadCancellationController.StopReason.PAUSED)
        val current = _packStates.value[tier]
        if (current is TtsPackInstallState.Downloading) {
            Timber.i(
                "event=tts_download_paused tier=%s pack=%s bytesDownloaded=%d totalBytes=%d",
                tier.name,
                packSpecProvider(tier).packId,
                current.bytesDownloaded,
                current.totalBytes
            )
            updateTierState(
                tier,
                TtsPackInstallState.Paused(
                    progress = current.progress,
                    bytesDownloaded = current.bytesDownloaded,
                    totalBytes = current.totalBytes,
                    cancelledByUser = false
                )
            )
        }
        handle.job?.cancel()
    }

    /**
     * Cancels an active download for [tier] while keeping any downloaded `.part` bytes
     * persisted on disk so a subsequent download resumes cleanly via HTTP Range.
     */
    fun cancelDownload(tier: TtsModelTier) {
        val handle = activeDownloads[tier] ?: return
        handle.cancellation.stop(DownloadCancellationController.StopReason.CANCELLED)
        val current = _packStates.value[tier]
        if (current is TtsPackInstallState.Downloading) {
            Timber.i(
                "event=tts_download_cancelled tier=%s pack=%s bytesDownloaded=%d totalBytes=%d",
                tier.name,
                packSpecProvider(tier).packId,
                current.bytesDownloaded,
                current.totalBytes
            )
            if (current.bytesDownloaded > 0L) {
                updateTierState(
                    tier,
                    TtsPackInstallState.Paused(
                        progress = current.progress,
                        bytesDownloaded = current.bytesDownloaded,
                        totalBytes = current.totalBytes,
                        cancelledByUser = true
                    )
                )
            } else {
                updateTierState(tier, TtsPackInstallState.NotInstalled)
            }
        }
        handle.job?.cancel()
    }

    /**
     * Suspends until the official archive for [tier] (and shared lexicon if absent) finishes
     * downloading, verifying SHA-256, and activating. Emits immediate connecting feedback
     * before entering IO/network operations.
     */
    suspend fun downloadVoicePack(tier: TtsModelTier): Result<ResolvedTtsModel.LocalFiles> {
        val controller = DownloadCancellationController()
        val handle = ActiveDownload(controller)
        val prior = activeDownloads.putIfAbsent(tier, handle)
        if (prior != null && prior.job?.isActive == true) {
            prior.job?.join()
            val resolved = resolveLocalPack(packSpecProvider(tier))
            return if (resolved != null) {
                Result.success(resolved)
            } else {
                val err = _packStates.value[tier] as? TtsPackInstallState.Error
                Result.failure(IllegalStateException(err?.reason ?: "Download did not complete"))
            }
        }
        if (prior != null) {
            activeDownloads[tier] = handle
        }

        emitImmediateConnectingState(tier)

        return withContext(ioDispatcher) {
            handle.job = coroutineContext[Job]
            try {
                executeDownload(tier, handle)
            } finally {
                activeDownloads.remove(tier, handle)
            }
        }
    }

    private fun emitImmediateConnectingState(tier: TtsModelTier) {
        val spec = packSpecProvider(tier)
        val current = _packStates.value[tier]
        val immediate = when {
            current is TtsPackInstallState.Paused && current.bytesDownloaded > 0L ->
                TtsPackInstallState.Downloading(
                    phase = TtsDownloadPhase.RESUMING,
                    progress = current.progress,
                    bytesDownloaded = current.bytesDownloaded,
                    totalBytes = current.totalBytes,
                    speedBytesPerSec = 0L,
                    isResuming = true
                )
            current is TtsPackInstallState.Error && current.canResume && current.bytesDownloaded > 0L ->
                TtsPackInstallState.Downloading(
                    phase = TtsDownloadPhase.RESUMING,
                    progress = current.progress,
                    bytesDownloaded = current.bytesDownloaded,
                    totalBytes = current.totalBytes,
                    speedBytesPerSec = 0L,
                    isResuming = true
                )
            else -> {
                val approxTotal = spec.approximateDownloadBytes +
                    if (cachedLexiconReady) 0L else lexiconSpec.approximateBytes
                TtsPackInstallState.Downloading(
                    phase = TtsDownloadPhase.CONNECTING,
                    progress = 0f,
                    bytesDownloaded = 0L,
                    totalBytes = approxTotal,
                    speedBytesPerSec = 0L,
                    isResuming = false
                )
            }
        }
        updateTierState(tier, immediate)
    }

    private suspend fun executeDownload(
        tier: TtsModelTier,
        handle: ActiveDownload
    ): Result<ResolvedTtsModel.LocalFiles> {
        val controller = handle.cancellation
        val tierMutex = tierMutexes.getValue(tier)
        return tierMutex.withLock {
            val spec = packSpecProvider(tier)
            val startedMs = System.currentTimeMillis()
            try {
                modelsRootDir.mkdirs()
                sharedDir.mkdirs()

                val archivePart = archivePartFile(spec)
                val archiveMeta = archiveMetaFile(spec)
                val existingLexicon = verifiedSharedLexiconFile()
                cachedLexiconReady = existingLexicon != null

                val initialPartial = inspectPersistedPartial(spec, cachedLexiconReady)
                Timber.i(
                    "event=tts_download_started tier=%s pack=%s resuming=%s offsetBytes=%d approxTotalBytes=%d lexiconReady=%s",
                    tier.name,
                    spec.packId,
                    initialPartial.hasResumableData,
                    initialPartial.bytesDownloaded,
                    initialPartial.totalBytes,
                    cachedLexiconReady
                )

                val archiveInitialBytes = if (archivePart.isFile) archivePart.length() else 0L
                val archiveInitialTotal = ResumableFileDownloader.readMeta(archiveMeta)
                    ?.totalBytes
                    ?.takeIf { it > 0L }
                    ?: spec.approximateDownloadBytes

                // Step 1: Ensure shared US English lexicon is present and verified.
                var completedLexiconBytes = 0L
                val lexiconFile = if (existingLexicon != null) {
                    existingLexicon
                } else {
                    val result = ensureLexiconDownloaded(
                        tier = tier,
                        ownerPackId = spec.packId,
                        archiveInitialBytes = archiveInitialBytes,
                        archiveInitialTotal = archiveInitialTotal,
                        controller = controller
                    )
                    completedLexiconBytes = result.second
                    result.first
                }

                // Step 2: Download official model archive with Range resume and smooth combined progress.
                val archiveResult = downloader.downloadToPartAndVerify(
                    url = spec.downloadUrl,
                    partFile = archivePart,
                    metaFile = archiveMeta,
                    expectedSha256 = spec.archiveSha256,
                    expectedApproxBytes = spec.approximateDownloadBytes,
                    fileLabel = spec.archiveFileName,
                    ownerPackId = spec.packId,
                    cancellation = controller,
                    onVerifying = {
                        updateTierState(tier, TtsPackInstallState.Verifying)
                    },
                    onProgress = { progress ->
                        val combinedDownloaded = completedLexiconBytes + progress.bytesDownloaded
                        val combinedTotal = (completedLexiconBytes + progress.totalBytes)
                            .coerceAtLeast(combinedDownloaded)
                        updateTierState(
                            tier,
                            TtsPackInstallState.Downloading(
                                phase = progress.phase,
                                progress = computeProgressRatio(combinedDownloaded, combinedTotal),
                                bytesDownloaded = combinedDownloaded,
                                totalBytes = combinedTotal,
                                speedBytesPerSec = progress.speedBytesPerSec,
                                retryAttempt = progress.retryAttempt,
                                maxRetryAttempts = progress.maxRetryAttempts,
                                isResuming = progress.isResuming || completedLexiconBytes > 0L
                            )
                        )
                    }
                )

                // Step 3: Extract and activate atomically, then remove `.part` files on success.
                updateTierState(tier, TtsPackInstallState.Verifying)
                val installed = try {
                    extractAndActivateArchive(
                        spec = spec,
                        archiveInput = FileInputStream(archiveResult.file),
                        lexiconFile = lexiconFile,
                        archiveSha256 = archiveResult.sha256
                    )
                } catch (extractFailure: Throwable) {
                    if (extractFailure is IllegalArgumentException || extractFailure is SecurityException) {
                        ResumableFileDownloader.deletePartFiles(archivePart, archiveMeta)
                    }
                    throw TtsDownloadException(
                        kind = TtsDownloadFailureKind.EXTRACTION_ERROR,
                        message = extractFailure.message ?: "Failed to extract voice pack archive.",
                        bytesDownloaded = if (archivePart.isFile) archivePart.length() else 0L,
                        cause = extractFailure
                    )
                }

                ResumableFileDownloader.deletePartFiles(archivePart, archiveMeta)

                updateTierState(
                    tier,
                    TtsPackInstallState.Ready(
                        sourceLabel = installed.sourceLabel,
                        sizeBytes = installed.totalSizeBytes,
                        verifiedSha256 = installed.manifestSha256
                    )
                )
                val elapsedMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                Timber.i(
                    "event=tts_pack_downloaded pack=%s bytes=%d sha256=%s elapsedMs=%d resumedFrom=%d rangeFallback=%s",
                    spec.packId,
                    installed.totalSizeBytes,
                    installed.manifestSha256.take(12),
                    elapsedMs,
                    archiveResult.resumedFromBytes,
                    archiveResult.rangeFallbackOccurred
                )
                Result.success(installed)
            } catch (cancellation: CancellationException) {
                val lexiconReadyNow = isSharedLexiconReadyReadOnly()
                cachedLexiconReady = lexiconReadyNow
                val partial = inspectPersistedPartial(spec, lexiconReadyNow)
                val stopReason = controller.stopReason
                if (activeDownloads[tier] === handle) {
                    if (stopReason == DownloadCancellationController.StopReason.CANCELLED && !partial.hasResumableData) {
                        updateTierState(tier, TtsPackInstallState.NotInstalled)
                    } else {
                        updateTierState(
                            tier,
                            TtsPackInstallState.Paused(
                                progress = partial.progress,
                                bytesDownloaded = partial.bytesDownloaded,
                                totalBytes = partial.totalBytes,
                                cancelledByUser = stopReason == DownloadCancellationController.StopReason.CANCELLED
                            )
                        )
                    }
                }
                if (stopReason == DownloadCancellationController.StopReason.NONE) {
                    throw cancellation
                }
                Result.failure(cancellation)
            } catch (failure: Throwable) {
                val lexiconReadyNow = isSharedLexiconReadyReadOnly()
                cachedLexiconReady = lexiconReadyNow
                val partial = inspectPersistedPartial(spec, lexiconReadyNow)
                val dlEx = failure as? TtsDownloadException
                val kind = dlEx?.kind ?: TtsDownloadFailureKind.UNKNOWN
                val reason = failure.message ?: failure.javaClass.simpleName
                val canResume = kind != TtsDownloadFailureKind.INTEGRITY_MISMATCH && partial.hasResumableData
                Timber.w(
                    failure,
                    "event=tts_pack_download_failed tier=%s pack=%s kind=%s offsetBytes=%d canResume=%s reason=%s",
                    tier.name,
                    spec.packId,
                    kind.name,
                    partial.bytesDownloaded,
                    canResume,
                    reason
                )
                updateTierState(
                    tier,
                    TtsPackInstallState.Error(
                        reason = reason,
                        failureKind = kind,
                        bytesDownloaded = if (canResume) partial.bytesDownloaded else 0L,
                        totalBytes = partial.totalBytes,
                        progress = if (canResume) partial.progress else 0f,
                        canResume = canResume
                    )
                )
                Result.failure(failure)
            }
        }
    }

    /**
     * Imports a local `.tar.bz2` or `.zip` voice pack via SAF (works 100% offline).
     * If the archive contains `lexicon-en-us.txt`, it is installed alongside the pack.
     * If the shared lexicon is not yet installed and not in the archive, reports a clear error.
     */
    suspend fun importVoicePack(tier: TtsModelTier, uri: Uri): Result<ResolvedTtsModel.LocalFiles> =
        withContext(ioDispatcher) {
            cancelDownload(tier)
            tierMutexes.getValue(tier).withLock {
                val spec = packSpecProvider(tier)
                runCatching {
                    modelsRootDir.mkdirs()
                    sharedDir.mkdirs()
                    updateTierState(tier, TtsPackInstallState.Verifying)

                    val tempArchive = File(modelsRootDir, "${spec.packId}.importing")
                    try {
                        val input = requireNotNull(appContext.contentResolver.openInputStream(uri)) {
                            "Unable to open selected voice pack."
                        }
                        input.use { src ->
                            FileOutputStream(tempArchive).use { dst -> src.copyTo(dst) }
                        }
                        require(tempArchive.length() > 0L) { "Selected voice pack file is empty." }
                        val archiveDigest = computeSha256(tempArchive)

                        val existingLexicon = verifiedSharedLexiconFile()
                        val installed = extractAndActivateArchive(
                            spec = spec,
                            archiveInput = FileInputStream(tempArchive),
                            lexiconFile = existingLexicon,
                            archiveSha256 = archiveDigest
                        )
                        ResumableFileDownloader.deletePartFiles(
                            archivePartFile(spec),
                            archiveMetaFile(spec)
                        )
                        updateTierState(
                            tier,
                            TtsPackInstallState.Ready(
                                sourceLabel = installed.sourceLabel,
                                sizeBytes = installed.totalSizeBytes,
                                verifiedSha256 = installed.manifestSha256
                            )
                        )
                        Timber.i(
                            "event=tts_pack_imported pack=%s bytes=%d sha256=%s",
                            spec.packId,
                            installed.totalSizeBytes,
                            installed.manifestSha256.take(12)
                        )
                        installed
                    } finally {
                        tempArchive.delete()
                    }
                }.onFailure { failure ->
                    Timber.w(failure, "event=tts_pack_import_failed pack=%s", spec.packId)
                    updateTierState(
                        tier,
                        TtsPackInstallState.Error(
                            reason = failure.message ?: failure.javaClass.simpleName,
                            failureKind = TtsDownloadFailureKind.EXTRACTION_ERROR
                        )
                    )
                }
            }
        }

    suspend fun deleteVoicePack(tier: TtsModelTier) = withContext(ioDispatcher) {
        cancelDownload(tier)
        tierMutexes.getValue(tier).withLock {
            val spec = packSpecProvider(tier)
            val packDir = File(modelsRootDir, spec.packId)
            runCatching { packDir.deleteRecursively() }
            ResumableFileDownloader.deletePartFiles(archivePartFile(spec), archiveMetaFile(spec))
            val lexiconMeta = ResumableFileDownloader.readMeta(lexiconMetaFile())
            if (lexiconMeta?.ownerPackId == spec.packId) {
                ResumableFileDownloader.deletePartFiles(lexiconPartFile(), lexiconMetaFile())
            }
            cachedLexiconReady = isSharedLexiconReadyReadOnly()
            updateTierState(tier, scanTier(tier, cachedLexiconReady))
            Timber.i("event=tts_pack_deleted pack=%s", spec.packId)
        }
    }

    private fun scanAllPacks(): Map<TtsModelTier, TtsPackInstallState> {
        cachedLexiconReady = isSharedLexiconReadyReadOnly()
        return TtsModelTier.entries.associateWith { tier ->
            scanTier(tier, cachedLexiconReady)
        }
    }

    /**
     * Read-only check for passive state scanning: never mutates or deletes files on disk.
     */
    private fun isSharedLexiconReadyReadOnly(): Boolean {
        val file = File(sharedDir, lexiconSpec.fileName)
        val marker = File(sharedDir, "${lexiconSpec.fileName}.sha256")
        return file.isFile &&
            file.length() > 0L &&
            marker.isFile &&
            marker.readText().trim().equals(lexiconSpec.sha256, ignoreCase = true)
    }

    private fun scanTier(tier: TtsModelTier, lexiconReady: Boolean): TtsPackInstallState {
        val spec = packSpecProvider(tier)
        return when (val resolved = resolveVerifiedModel(tier)) {
            is ResolvedTtsModel.AssetPack -> TtsPackInstallState.Ready(
                sourceLabel = resolved.sourceLabel,
                sizeBytes = resolved.spec.approximateDownloadBytes,
                verifiedSha256 = resolved.spec.archiveSha256
            )
            is ResolvedTtsModel.LocalFiles -> TtsPackInstallState.Ready(
                sourceLabel = resolved.sourceLabel,
                sizeBytes = resolved.totalSizeBytes,
                verifiedSha256 = resolved.manifestSha256
            )
            null -> {
                val partial = inspectPersistedPartial(spec, lexiconReady)
                if (partial.hasResumableData) {
                    TtsPackInstallState.Paused(
                        progress = partial.progress,
                        bytesDownloaded = partial.bytesDownloaded,
                        totalBytes = partial.totalBytes,
                        cancelledByUser = false
                    )
                } else {
                    TtsPackInstallState.NotInstalled
                }
            }
        }
    }

    private fun inspectPersistedPartial(
        spec: TtsModelPackSpec,
        lexiconReady: Boolean
    ): PersistedPartialProgress {
        val archivePart = archivePartFile(spec)
        val archiveMeta = ResumableFileDownloader.readMeta(archiveMetaFile(spec))
        val archiveBytes = if (archivePart.isFile) archivePart.length() else 0L
        val archiveTotal = archiveMeta?.totalBytes?.takeIf { it > 0L } ?: spec.approximateDownloadBytes

        if (lexiconReady) {
            return PersistedPartialProgress(
                bytesDownloaded = archiveBytes,
                totalBytes = archiveTotal.coerceAtLeast(archiveBytes),
                hasResumableData = archiveBytes > 0L
            )
        }

        val lexPart = lexiconPartFile()
        val lexMeta = ResumableFileDownloader.readMeta(lexiconMetaFile())
        val lexBytes = if (lexPart.isFile) lexPart.length() else 0L
        val lexTotal = lexMeta?.totalBytes?.takeIf { it > 0L } ?: lexiconSpec.approximateBytes
        val lexOwnedByTier = lexBytes > 0L && (lexMeta?.ownerPackId == null || lexMeta.ownerPackId == spec.packId)

        val hasResumable = archiveBytes > 0L || lexOwnedByTier
        val combinedDownloaded = (if (hasResumable) lexBytes else 0L) + archiveBytes
        val combinedTotal = (lexTotal + archiveTotal).coerceAtLeast(combinedDownloaded)
        return PersistedPartialProgress(
            bytesDownloaded = combinedDownloaded,
            totalBytes = combinedTotal,
            hasResumableData = hasResumable
        )
    }

    private fun resolveLocalPack(spec: TtsModelPackSpec): ResolvedTtsModel.LocalFiles? {
        val packDir = File(modelsRootDir, spec.packId)
        if (!packDir.isDirectory) return null

        val modelFile = File(packDir, spec.modelFileName)
        val voicesFile = File(packDir, spec.voicesFileName)
        val tokensFile = File(packDir, spec.tokensFileName)
        val packLexicon = File(packDir, lexiconSpec.fileName)
        val sharedLexicon = File(sharedDir, lexiconSpec.fileName)
        val lexiconFile = when {
            packLexicon.isFile && packLexicon.length() > 0L -> packLexicon
            sharedLexicon.isFile && sharedLexicon.length() > 0L -> sharedLexicon
            else -> return null
        }

        if (!modelFile.isFile || modelFile.length() <= 0L) return null
        if (!voicesFile.isFile || voicesFile.length() <= 0L) return null
        if (!tokensFile.isFile || tokensFile.length() <= 0L) return null

        val manifestFile = File(packDir, MANIFEST_FILE_NAME)
        val manifestSha = verifyManifest(manifestFile, modelFile, voicesFile, tokensFile)
            ?: return null

        val totalSize = modelFile.length() + voicesFile.length() + tokensFile.length()
        return ResolvedTtsModel.LocalFiles(
            spec = spec,
            directory = packDir,
            modelFile = modelFile,
            voicesFile = voicesFile,
            tokensFile = tokensFile,
            lexiconFile = lexiconFile,
            totalSizeBytes = totalSize,
            manifestSha256 = manifestSha
        )
    }

    /**
     * Verifies manifest metadata (exact file sizes + stored digests) quickly without
     * re-hashing 100MB+ ONNX files on every notification.
     */
    private fun verifyManifest(
        manifestFile: File,
        modelFile: File,
        voicesFile: File,
        tokensFile: File
    ): String? {
        if (!manifestFile.isFile) return null
        return runCatching {
            val json = JSONObject(manifestFile.readText())
            val expectedModelSize = json.optLong("modelBytes", -1L)
            val expectedVoicesSize = json.optLong("voicesBytes", -1L)
            val expectedTokensSize = json.optLong("tokensBytes", -1L)
            val digest = json.optString("archiveSha256", "")
            if (
                expectedModelSize != modelFile.length() ||
                expectedVoicesSize != voicesFile.length() ||
                expectedTokensSize != tokensFile.length() ||
                digest.length < 16
            ) {
                Timber.w("event=tts_manifest_mismatch dir=%s", manifestFile.parentFile?.name)
                null
            } else {
                digest
            }
        }.onFailure {
            Timber.w(it, "event=tts_manifest_parse_failed")
        }.getOrNull()
    }

    private fun verifiedSharedLexiconFile(): File? {
        val file = File(sharedDir, lexiconSpec.fileName)
        val marker = File(sharedDir, "${lexiconSpec.fileName}.sha256")
        if (!file.isFile || file.length() <= 0L) return null
        if (marker.isFile && marker.readText().trim().equals(lexiconSpec.sha256, ignoreCase = true)) {
            return file
        }
        val actual = computeSha256(file)
        return if (actual.equals(lexiconSpec.sha256, ignoreCase = true)) {
            marker.writeText(actual)
            file
        } else {
            file.delete()
            marker.delete()
            null
        }
    }

    private suspend fun ensureLexiconDownloaded(
        tier: TtsModelTier,
        ownerPackId: String,
        archiveInitialBytes: Long,
        archiveInitialTotal: Long,
        controller: DownloadCancellationController
    ): Pair<File, Long> = lexiconMutex.withLock {
        verifiedSharedLexiconFile()?.let { existing ->
            cachedLexiconReady = true
            return existing to existing.length()
        }

        val partFile = lexiconPartFile()
        val metaFile = lexiconMetaFile()
        val targetFile = File(sharedDir, lexiconSpec.fileName)
        val markerFile = File(sharedDir, "${lexiconSpec.fileName}.sha256")

        val result = downloader.downloadToPartAndVerify(
            url = lexiconSpec.downloadUrl,
            partFile = partFile,
            metaFile = metaFile,
            expectedSha256 = lexiconSpec.sha256,
            expectedApproxBytes = lexiconSpec.approximateBytes,
            fileLabel = lexiconSpec.fileName,
            ownerPackId = ownerPackId,
            cancellation = controller,
            onProgress = { progress ->
                val combinedDownloaded = progress.bytesDownloaded + archiveInitialBytes
                val combinedTotal = (progress.totalBytes + archiveInitialTotal)
                    .coerceAtLeast(combinedDownloaded)
                updateTierState(
                    tier,
                    TtsPackInstallState.Downloading(
                        phase = progress.phase,
                        progress = computeProgressRatio(combinedDownloaded, combinedTotal),
                        bytesDownloaded = combinedDownloaded,
                        totalBytes = combinedTotal,
                        speedBytesPerSec = progress.speedBytesPerSec,
                        retryAttempt = progress.retryAttempt,
                        maxRetryAttempts = progress.maxRetryAttempts,
                        isResuming = progress.isResuming || archiveInitialBytes > 0L
                    )
                )
            }
        )

        if (targetFile.exists()) targetFile.delete()
        check(result.file.renameTo(targetFile)) { "Unable to activate lexicon file." }
        metaFile.delete()
        markerFile.writeText(result.sha256)
        cachedLexiconReady = true
        targetFile to result.totalBytes
    }

    internal fun extractAndActivateArchive(
        spec: TtsModelPackSpec,
        archiveInput: InputStream,
        lexiconFile: File?,
        archiveSha256: String
    ): ResolvedTtsModel.LocalFiles {
        val stagingDir = File(modelsRootDir, "${spec.packId}.staging")
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val wantedFiles = setOf(
            spec.modelFileName,
            spec.voicesFileName,
            spec.tokensFileName,
            lexiconSpec.fileName
        )

        try {
            BufferedInputStream(archiveInput).use { buffered ->
                buffered.mark(4)
                val header = ByteArray(4)
                val headerRead = buffered.read(header)
                buffered.reset()

                when {
                    headerRead >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() ->
                        extractZip(buffered, stagingDir, wantedFiles)
                    headerRead >= 3 &&
                        header[0] == 'B'.code.toByte() &&
                        header[1] == 'Z'.code.toByte() &&
                        header[2] == 'h'.code.toByte() ->
                        extractTarBz2(buffered, stagingDir, wantedFiles)
                    else -> throw IllegalArgumentException(
                        "Unsupported voice pack format. Expected .tar.bz2 or .zip archive."
                    )
                }
            }

            val stagedModel = File(stagingDir, spec.modelFileName)
            val stagedVoices = File(stagingDir, spec.voicesFileName)
            val stagedTokens = File(stagingDir, spec.tokensFileName)
            require(stagedModel.isFile && stagedModel.length() > 0L) {
                "Voice pack is missing ${spec.modelFileName}."
            }
            require(stagedVoices.isFile && stagedVoices.length() > 0L) {
                "Voice pack is missing ${spec.voicesFileName}."
            }
            require(stagedTokens.isFile && stagedTokens.length() > 0L) {
                "Voice pack is missing ${spec.tokensFileName}."
            }

            val stagedLexicon = File(stagingDir, lexiconSpec.fileName)
            val resolvedLexicon = when {
                stagedLexicon.isFile && stagedLexicon.length() > 0L -> stagedLexicon
                lexiconFile != null && lexiconFile.isFile && lexiconFile.length() > 0L -> lexiconFile
                else -> throw IllegalStateException(
                    "Missing ${lexiconSpec.fileName}. Download once or include it in the archive."
                )
            }

            val manifestJson = JSONObject().apply {
                put("packId", spec.packId)
                put("version", spec.version)
                put("archiveSha256", archiveSha256)
                put("modelBytes", stagedModel.length())
                put("modelSha256", computeSha256(stagedModel))
                put("voicesBytes", stagedVoices.length())
                put("voicesSha256", computeSha256(stagedVoices))
                put("tokensBytes", stagedTokens.length())
                put("tokensSha256", computeSha256(stagedTokens))
            }
            File(stagingDir, MANIFEST_FILE_NAME).writeText(manifestJson.toString(2))

            val finalDir = File(modelsRootDir, spec.packId)
            val backupDir = File(modelsRootDir, "${spec.packId}.old")
            if (backupDir.exists()) backupDir.deleteRecursively()
            if (finalDir.exists()) {
                check(finalDir.renameTo(backupDir)) { "Unable to replace previous voice pack." }
            }
            if (!stagingDir.renameTo(finalDir)) {
                if (backupDir.exists()) backupDir.renameTo(finalDir)
                throw IllegalStateException("Unable to activate voice pack directory.")
            }
            backupDir.deleteRecursively()

            val finalLexicon = if (resolvedLexicon.parentFile == stagingDir) {
                File(finalDir, resolvedLexicon.name)
            } else {
                resolvedLexicon
            }

            val modelFile = File(finalDir, spec.modelFileName)
            val voicesFile = File(finalDir, spec.voicesFileName)
            val tokensFile = File(finalDir, spec.tokensFileName)
            return ResolvedTtsModel.LocalFiles(
                spec = spec,
                directory = finalDir,
                modelFile = modelFile,
                voicesFile = voicesFile,
                tokensFile = tokensFile,
                lexiconFile = finalLexicon,
                totalSizeBytes = modelFile.length() + voicesFile.length() + tokensFile.length(),
                manifestSha256 = archiveSha256
            )
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }
    }

    private fun extractTarBz2(
        input: InputStream,
        stagingDir: File,
        wantedFiles: Set<String>
    ) {
        BZip2CompressorInputStream(input).use { bz2 ->
            TarArchiveInputStream(bz2).use { tar ->
                var entry = tar.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val safeName = safeFlatFileName(entry.name)
                        if (safeName != null && safeName in wantedFiles) {
                            val outFile = safeChildFile(stagingDir, safeName)
                            FileOutputStream(outFile).use { out -> tar.copyTo(out) }
                        }
                    }
                    entry = tar.nextEntry
                }
            }
        }
    }

    private fun extractZip(
        input: InputStream,
        stagingDir: File,
        wantedFiles: Set<String>
    ) {
        ZipInputStream(input).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val safeName = safeFlatFileName(entry.name)
                    if (safeName != null && safeName in wantedFiles) {
                        val outFile = safeChildFile(stagingDir, safeName)
                        FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    private fun safeFlatFileName(entryName: String): String? {
        val normalized = entryName.replace('\\', '/')
        if (normalized.contains("..") || normalized.startsWith("/")) {
            throw SecurityException("Rejected archive entry with path traversal: $entryName")
        }
        // Skip espeak-ng-data completely: sherpa-onnx v2.0.4 uses lexicon-en-us.txt instead.
        if (normalized.contains("espeak-ng-data/")) return null
        val base = normalized.substringAfterLast('/')
        return base.takeIf { it.isNotEmpty() && !it.startsWith(".") }
    }

    private fun safeChildFile(parent: File, fileName: String): File {
        val child = File(parent, fileName)
        val canonicalParent = parent.canonicalPath
        val canonicalChild = child.canonicalPath
        if (!canonicalChild.startsWith("$canonicalParent${File.separator}")) {
            throw SecurityException("Archive extraction escaped target directory.")
        }
        return child
    }

    internal fun archivePartFile(spec: TtsModelPackSpec): File =
        File(modelsRootDir, "${spec.archiveFileName}$PART_SUFFIX")

    internal fun archiveMetaFile(spec: TtsModelPackSpec): File =
        File(modelsRootDir, "${spec.archiveFileName}$PART_META_SUFFIX")

    internal fun lexiconPartFile(): File =
        File(sharedDir, "${lexiconSpec.fileName}$PART_SUFFIX")

    internal fun lexiconMetaFile(): File =
        File(sharedDir, "${lexiconSpec.fileName}$PART_META_SUFFIX")

    private fun updateTierState(tier: TtsModelTier, state: TtsPackInstallState) {
        _packStates.value = _packStates.value.toMutableMap().apply { put(tier, state) }
    }

    companion object {
        const val ROOT_DIR_NAME = "tts_models"
        const val MANIFEST_FILE_NAME = "manifest.json"
        const val PART_SUFFIX = ".part"
        const val PART_META_SUFFIX = ".part.meta"

        private const val CONNECT_TIMEOUT_SECONDS = 15L
        private const val READ_TIMEOUT_SECONDS = 20L
        private const val WRITE_TIMEOUT_SECONDS = 15L

        internal fun computeProgressRatio(downloaded: Long, total: Long): Float =
            if (total > 0L) {
                (downloaded.toDouble() / total.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }

        fun computeSha256(file: File): String = ResumableFileDownloader.computeSha256(file)

        fun defaultDownloadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
