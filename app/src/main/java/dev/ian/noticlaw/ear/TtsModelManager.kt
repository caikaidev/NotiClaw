package dev.ian.noticlaw.ear

import android.content.Context
import android.net.Uri
import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsModelPackSpec
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.json.JSONObject
import timber.log.Timber
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

sealed interface TtsPackInstallState {
    data object NotInstalled : TtsPackInstallState
    data class Downloading(val progress: Float, val bytesDownloaded: Long, val totalBytes: Long) : TtsPackInstallState
    data object Verifying : TtsPackInstallState
    data class Ready(
        val sourceLabel: String,
        val sizeBytes: Long,
        val verifiedSha256: String
    ) : TtsPackInstallState
    data class Error(val reason: String) : TtsPackInstallState
}

/**
 * Manages on-device sherpa-onnx TTS voice packs (Lightweight KittenTTS Nano & Flagship Kokoro-82M)
 * and the shared Apache-2.0 US English lexicon.
 *
 * Security & integrity invariants:
 * - Prefers Asset Pack / bundled assets when available (zero INTERNET permission needed).
 * - Downloads use HTTPS only and verify exact pinned SHA-256 digests before extraction.
 * - Archive extraction strips `espeak-ng-data/`, blocks path traversal (zip-slip), and activates
 *   atomically only after all required files pass verification and a manifest SHA-256 is written.
 * - Missing or corrupted files never crash: [resolveVerifiedModel] returns null so playback
 *   degrades cleanly to offline Android system TTS.
 */
class TtsModelManager(
    context: Context,
    private val assetSource: TtsModelAssetSource = AndroidAssetManagerTtsSource(context),
    private val modelsRootDir: File = File(context.applicationContext.filesDir, ROOT_DIR_NAME),
    private val httpClient: OkHttpClient = defaultDownloadClient()
) {
    private val appContext = context.applicationContext
    private val installMutex = Mutex()
    private val sharedDir = File(modelsRootDir, EarTtsCatalog.SHARED_ASSET_DIR)

    private val _packStates = MutableStateFlow(scanAllPacks())
    val packStates: StateFlow<Map<TtsModelTier, TtsPackInstallState>> = _packStates.asStateFlow()

    val isPlayAssetDeliveryIntegrated: Boolean
        get() = assetSource.isPlayAssetDeliveryIntegrated()

    fun refreshStates() {
        _packStates.value = scanAllPacks()
    }

    /**
     * Resolves a verified model for [tier], returning null if missing or corrupted.
     * Safe to invoke on background threads; never throws.
     */
    fun resolveVerifiedModel(tier: TtsModelTier): ResolvedTtsModel? {
        val spec = EarTtsCatalog.specFor(tier)
        // 1. Prefer bundled / Play Asset Delivery install-time pack (zero copy, zero INTERNET).
        runCatching { assetSource.resolveBundledPack(spec) }
            .onFailure { Timber.w(it, "event=tts_asset_resolve_failed pack=%s", spec.packId) }
            .getOrNull()
            ?.let { return it }

        // 2. Fall back to verified app-private storage.
        return resolveLocalPack(spec)
    }

    /**
     * Downloads the official archive for [tier] (and shared lexicon if absent) over HTTPS,
     * verifies pinned SHA-256 digests, extracts required files, and writes a local manifest.
     */
    suspend fun downloadVoicePack(tier: TtsModelTier): Result<ResolvedTtsModel.LocalFiles> =
        withContext(Dispatchers.IO) {
            installMutex.withLock {
                val spec = EarTtsCatalog.specFor(tier)
                runCatching {
                    modelsRootDir.mkdirs()
                    sharedDir.mkdirs()

                    // Step 1: Ensure shared US English lexicon is present and verified.
                    val lexiconFile = ensureLexiconDownloaded(tier)

                    // Step 2: Download official model archive with progress reporting.
                    val tempArchive = File(modelsRootDir, "${spec.packId}.downloading")
                    try {
                        downloadFileVerified(
                            url = spec.downloadUrl,
                            destination = tempArchive,
                            expectedSha256 = spec.archiveSha256,
                            expectedApproxBytes = spec.approximateDownloadBytes,
                            onProgress = { downloaded, total ->
                                val ratio = if (total > 0L) {
                                    (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                updateTierState(
                                    tier,
                                    TtsPackInstallState.Downloading(
                                        progress = ratio,
                                        bytesDownloaded = downloaded,
                                        totalBytes = total
                                    )
                                )
                            }
                        )

                        updateTierState(tier, TtsPackInstallState.Verifying)
                        val installed = extractAndActivateArchive(
                            spec = spec,
                            archiveInput = FileInputStream(tempArchive),
                            lexiconFile = lexiconFile,
                            archiveSha256 = spec.archiveSha256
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
                            "event=tts_pack_downloaded pack=%s bytes=%d sha256=%s",
                            spec.packId,
                            installed.totalSizeBytes,
                            installed.manifestSha256.take(12)
                        )
                        installed
                    } finally {
                        tempArchive.delete()
                    }
                }.onFailure { failure ->
                    Timber.w(failure, "event=tts_pack_download_failed pack=%s", spec.packId)
                    updateTierState(
                        tier,
                        TtsPackInstallState.Error(failure.message ?: failure.javaClass.simpleName)
                    )
                }
            }
        }

    /**
     * Imports a local `.tar.bz2` or `.zip` voice pack via SAF (works 100% offline).
     * If the archive contains `lexicon-en-us.txt`, it is installed alongside the pack.
     * If the shared lexicon is not yet installed and not in the archive, reports a clear error.
     */
    suspend fun importVoicePack(tier: TtsModelTier, uri: Uri): Result<ResolvedTtsModel.LocalFiles> =
        withContext(Dispatchers.IO) {
            installMutex.withLock {
                val spec = EarTtsCatalog.specFor(tier)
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
                        TtsPackInstallState.Error(failure.message ?: failure.javaClass.simpleName)
                    )
                }
            }
        }

    suspend fun deleteVoicePack(tier: TtsModelTier) = withContext(Dispatchers.IO) {
        installMutex.withLock {
            val spec = EarTtsCatalog.specFor(tier)
            val packDir = File(modelsRootDir, spec.packId)
            runCatching { packDir.deleteRecursively() }
            refreshStates()
            Timber.i("event=tts_pack_deleted pack=%s", spec.packId)
        }
    }

    private fun scanAllPacks(): Map<TtsModelTier, TtsPackInstallState> =
        TtsModelTier.entries.associateWith { tier ->
            when (val resolved = resolveVerifiedModel(tier)) {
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
                null -> TtsPackInstallState.NotInstalled
            }
        }

    private fun resolveLocalPack(spec: TtsModelPackSpec): ResolvedTtsModel.LocalFiles? {
        val packDir = File(modelsRootDir, spec.packId)
        if (!packDir.isDirectory) return null

        val modelFile = File(packDir, spec.modelFileName)
        val voicesFile = File(packDir, spec.voicesFileName)
        val tokensFile = File(packDir, spec.tokensFileName)
        val packLexicon = File(packDir, EarTtsCatalog.US_ENGLISH_LEXICON.fileName)
        val sharedLexicon = File(sharedDir, EarTtsCatalog.US_ENGLISH_LEXICON.fileName)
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
        val lexiconSpec = EarTtsCatalog.US_ENGLISH_LEXICON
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

    private fun ensureLexiconDownloaded(tier: TtsModelTier): File {
        verifiedSharedLexiconFile()?.let { return it }
        val lexiconSpec = EarTtsCatalog.US_ENGLISH_LEXICON
        val tempFile = File(sharedDir, "${lexiconSpec.fileName}.downloading")
        val targetFile = File(sharedDir, lexiconSpec.fileName)
        val markerFile = File(sharedDir, "${lexiconSpec.fileName}.sha256")
        try {
            downloadFileVerified(
                url = lexiconSpec.downloadUrl,
                destination = tempFile,
                expectedSha256 = lexiconSpec.sha256,
                expectedApproxBytes = lexiconSpec.approximateBytes,
                onProgress = { downloaded, total ->
                    val ratio = if (total > 0L) {
                        (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) * 0.1f
                    } else {
                        0f
                    }
                    updateTierState(
                        tier,
                        TtsPackInstallState.Downloading(
                            progress = ratio,
                            bytesDownloaded = downloaded,
                            totalBytes = total
                        )
                    )
                }
            )
            if (targetFile.exists()) targetFile.delete()
            check(tempFile.renameTo(targetFile)) { "Unable to activate lexicon file." }
            markerFile.writeText(lexiconSpec.sha256)
            return targetFile
        } finally {
            tempFile.delete()
        }
    }

    private fun downloadFileVerified(
        url: String,
        destination: File,
        expectedSha256: String,
        expectedApproxBytes: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ) {
        require(url.startsWith("https://")) { "Model downloads must use HTTPS." }
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            require(response.isSuccessful) { "Download failed with HTTP ${response.code}." }
            val body = requireNotNull(response.body) { "Empty response body." }
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedApproxBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastReported = 0L

            body.byteStream().use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(IO_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= PROGRESS_REPORT_INTERVAL_BYTES) {
                            lastReported = downloaded
                            onProgress(downloaded, totalBytes)
                        }
                    }
                }
            }
            onProgress(downloaded, totalBytes)

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                destination.delete()
                throw IllegalStateException("SHA-256 verification failed for downloaded model.")
            }
        }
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
            EarTtsCatalog.US_ENGLISH_LEXICON.fileName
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

            val stagedLexicon = File(stagingDir, EarTtsCatalog.US_ENGLISH_LEXICON.fileName)
            val resolvedLexicon = when {
                stagedLexicon.isFile && stagedLexicon.length() > 0L -> stagedLexicon
                lexiconFile != null && lexiconFile.isFile && lexiconFile.length() > 0L -> lexiconFile
                else -> throw IllegalStateException(
                    "Missing ${EarTtsCatalog.US_ENGLISH_LEXICON.fileName}. Download once or include it in the archive."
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

    private fun updateTierState(tier: TtsModelTier, state: TtsPackInstallState) {
        _packStates.value = _packStates.value.toMutableMap().apply { put(tier, state) }
    }

    companion object {
        const val ROOT_DIR_NAME = "tts_models"
        const val MANIFEST_FILE_NAME = "manifest.json"
        private const val IO_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_REPORT_INTERVAL_BYTES = 256 * 1024L

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun defaultDownloadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
