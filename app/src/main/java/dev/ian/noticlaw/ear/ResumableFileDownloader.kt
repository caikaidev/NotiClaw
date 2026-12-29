package dev.ian.noticlaw.ear

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

enum class TtsDownloadPhase {
    CONNECTING,
    RESUMING,
    DOWNLOADING,
    RECONNECTING
}

enum class TtsDownloadFailureKind {
    NETWORK_UNAVAILABLE,
    TIMEOUT,
    HTTP_ERROR,
    IO_ERROR,
    INTEGRITY_MISMATCH,
    EXTRACTION_ERROR,
    UNKNOWN
}

class TtsDownloadException(
    val kind: TtsDownloadFailureKind,
    message: String,
    val httpCode: Int? = null,
    val bytesDownloaded: Long = 0L,
    cause: Throwable? = null
) : IOException(message, cause)

internal data class PartMetadata(
    val url: String,
    val etag: String?,
    val lastModified: String?,
    val totalBytes: Long,
    val ownerPackId: String? = null,
    val updatedAtMillis: Long = 0L
)

internal data class FileDownloadProgress(
    val phase: TtsDownloadPhase,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val retryAttempt: Int = 0,
    val maxRetryAttempts: Int = 0,
    val isResuming: Boolean = false
)

internal data class DownloadFileResult(
    val file: File,
    val totalBytes: Long,
    val sha256: String,
    val resumedFromBytes: Long,
    val rangeFallbackOccurred: Boolean
)

internal data class ParsedContentRange(
    val start: Long?,
    val end: Long?,
    val total: Long?
)

internal class DownloadCancellationController {
    enum class StopReason {
        NONE,
        PAUSED,
        CANCELLED
    }

    private val lock = Any()

    @Volatile
    var stopReason: StopReason = StopReason.NONE
        private set

    private var activeCall: Call? = null

    val isStopped: Boolean
        get() = stopReason != StopReason.NONE

    fun attachCall(call: Call): Boolean {
        synchronized(lock) {
            if (stopReason != StopReason.NONE) {
                call.cancel()
                return false
            }
            activeCall = call
            return true
        }
    }

    fun clearCall(call: Call) {
        synchronized(lock) {
            if (activeCall === call) {
                activeCall = null
            }
        }
    }

    fun stop(reason: StopReason) {
        require(reason != StopReason.NONE)
        val callToCancel = synchronized(lock) {
            if (stopReason == StopReason.NONE) {
                stopReason = reason
            }
            activeCall
        }
        callToCancel?.cancel()
    }
}

/**
 * Resumable HTTPS file downloader with persistent `.part` files, HTTP Range support,
 * automatic fallback to full download when the server does not support Range (HTTP 200/416
 * or mismatched Content-Range), weak-network retry with backoff, throttled smooth progress +
 * EMA speed reporting, and full-file SHA-256 verification.
 */
internal class ResumableFileDownloader(
    private val httpClient: OkHttpClient,
    private val requireHttps: Boolean = true,
    private val maxConsecutiveRetries: Int = DEFAULT_MAX_CONSECUTIVE_RETRIES,
    private val maxTotalRetries: Int = DEFAULT_MAX_TOTAL_RETRIES,
    private val progressIntervalMs: Long = DEFAULT_PROGRESS_INTERVAL_MS,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val retryBackoffMillis: (attempt: Int) -> Long = { attempt ->
        (BASE_RETRY_BACKOFF_MS * (1L shl (attempt - 1).coerceAtMost(3))).coerceAtMost(MAX_RETRY_BACKOFF_MS)
    },
    private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) }
) {
    suspend fun downloadToPartAndVerify(
        url: String,
        partFile: File,
        metaFile: File,
        expectedSha256: String,
        expectedApproxBytes: Long,
        fileLabel: String,
        ownerPackId: String? = null,
        cancellation: DownloadCancellationController = DownloadCancellationController(),
        onVerifying: () -> Unit = {},
        onProgress: (FileDownloadProgress) -> Unit
    ): DownloadFileResult {
        if (requireHttps && !url.startsWith("https://")) {
            throw TtsDownloadException(
                kind = TtsDownloadFailureKind.UNKNOWN,
                message = "Model downloads must use HTTPS."
            )
        }

        partFile.parentFile?.mkdirs()

        var meta = readMeta(metaFile)
        var existingBytes = if (partFile.isFile) partFile.length() else 0L

        if (existingBytes > 0L && meta != null && meta.url != url) {
            Timber.i("event=tts_download_part_discarded file=%s reason=url_changed", fileLabel)
            deletePartFiles(partFile, metaFile)
            meta = null
            existingBytes = 0L
        }

        if (existingBytes > 0L && meta != null && meta.totalBytes > 0L) {
            if (existingBytes > meta.totalBytes) {
                Timber.w(
                    "event=tts_download_part_discarded file=%s reason=oversized bytes=%d expected=%d",
                    fileLabel,
                    existingBytes,
                    meta.totalBytes
                )
                deletePartFiles(partFile, metaFile)
                meta = null
                existingBytes = 0L
            } else if (existingBytes == meta.totalBytes) {
                onVerifying()
                val existingSha = computeSha256(partFile)
                if (existingSha.equals(expectedSha256, ignoreCase = true)) {
                    Timber.i(
                        "event=tts_download_part_already_complete file=%s bytes=%d",
                        fileLabel,
                        existingBytes
                    )
                    onProgress(
                        FileDownloadProgress(
                            phase = TtsDownloadPhase.DOWNLOADING,
                            bytesDownloaded = existingBytes,
                            totalBytes = existingBytes,
                            speedBytesPerSec = 0L,
                            isResuming = true
                        )
                    )
                    return DownloadFileResult(
                        file = partFile,
                        totalBytes = existingBytes,
                        sha256 = existingSha,
                        resumedFromBytes = existingBytes,
                        rangeFallbackOccurred = false
                    )
                } else {
                    Timber.w(
                        "event=tts_download_part_discarded file=%s reason=complete_part_sha_mismatch",
                        fileLabel
                    )
                    deletePartFiles(partFile, metaFile)
                    meta = null
                    existingBytes = 0L
                }
            }
        }

        val initialResumedBytes = existingBytes
        val downloadStartedMs = clockMillis()
        var knownTotalBytes = meta?.totalBytes?.takeIf { it > 0L } ?: expectedApproxBytes
        var consecutiveFailures = 0
        var totalRetries = 0
        var forceFullDownload = false
        var rangeFallbackOccurred = false

        while (true) {
            if (cancellation.isStopped) {
                throw CancellationException("Download stopped (${cancellation.stopReason})")
            }

            val currentOffset = if (forceFullDownload || !partFile.isFile) 0L else partFile.length()
            val useRange = currentOffset > 0L && !forceFullDownload

            if (totalRetries == 0) {
                onProgress(
                    FileDownloadProgress(
                        phase = if (useRange) TtsDownloadPhase.RESUMING else TtsDownloadPhase.CONNECTING,
                        bytesDownloaded = currentOffset,
                        totalBytes = knownTotalBytes.coerceAtLeast(currentOffset),
                        speedBytesPerSec = 0L,
                        isResuming = useRange
                    )
                )
            }

            var bytesWrittenThisAttempt = 0L
            try {
                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("Accept-Encoding", "identity")
                    .get()
                if (useRange) {
                    requestBuilder.header("Range", "bytes=$currentOffset-")
                    val validator = meta?.etag
                        ?.takeIf { it.isNotBlank() && !it.startsWith("W/", ignoreCase = true) }
                        ?: meta?.lastModified?.takeIf { it.isNotBlank() }
                    if (validator != null) {
                        requestBuilder.header("If-Range", validator)
                    }
                }

                val call = httpClient.newCall(requestBuilder.build())
                if (!cancellation.attachCall(call)) {
                    throw CancellationException("Download stopped (${cancellation.stopReason})")
                }

                val connectStartMs = clockMillis()
                try {
                    call.execute().use { response ->
                        val connectMs = (clockMillis() - connectStartMs).coerceAtLeast(0L)
                        val code = response.code
                        val contentRangeHeader = response.header("Content-Range")
                        val responseEtag = response.header("ETag")
                        val responseLastModified = response.header("Last-Modified")

                        if (code == HTTP_RANGE_NOT_SATISFIABLE) {
                            val parsed416 = parseContentRange(contentRangeHeader)
                            val serverTotal = parsed416?.total
                            if (serverTotal != null && currentOffset == serverTotal && partFile.isFile) {
                                val existingSha = computeSha256(partFile)
                                if (existingSha.equals(expectedSha256, ignoreCase = true)) {
                                    Timber.i(
                                        "event=tts_download_416_already_complete file=%s bytes=%d",
                                        fileLabel,
                                        currentOffset
                                    )
                                    onProgress(
                                        FileDownloadProgress(
                                            phase = TtsDownloadPhase.DOWNLOADING,
                                            bytesDownloaded = currentOffset,
                                            totalBytes = serverTotal,
                                            speedBytesPerSec = 0L,
                                            isResuming = true
                                        )
                                    )
                                    return DownloadFileResult(
                                        file = partFile,
                                        totalBytes = serverTotal,
                                        sha256 = existingSha,
                                        resumedFromBytes = initialResumedBytes,
                                        rangeFallbackOccurred = rangeFallbackOccurred
                                    )
                                }
                            }
                            Timber.w(
                                "event=tts_download_range_fallback file=%s reason=http_416 previousOffset=%d contentRange=%s",
                                fileLabel,
                                currentOffset,
                                contentRangeHeader ?: "none"
                            )
                            deletePartFiles(partFile, metaFile)
                            meta = null
                            rangeFallbackOccurred = true
                            forceFullDownload = true
                            knownTotalBytes = serverTotal ?: expectedApproxBytes
                            onProgress(
                                FileDownloadProgress(
                                    phase = TtsDownloadPhase.CONNECTING,
                                    bytesDownloaded = 0L,
                                    totalBytes = knownTotalBytes,
                                    speedBytesPerSec = 0L,
                                    isResuming = false
                                )
                            )
                            continue
                        }

                        if (!response.isSuccessful) {
                            throw TtsDownloadException(
                                kind = TtsDownloadFailureKind.HTTP_ERROR,
                                message = "HTTP $code",
                                httpCode = code,
                                bytesDownloaded = currentOffset
                            )
                        }

                        val body = response.body ?: throw TtsDownloadException(
                            kind = TtsDownloadFailureKind.IO_ERROR,
                            message = "Empty response body",
                            httpCode = code,
                            bytesDownloaded = currentOffset
                        )

                        val appendMode: Boolean
                        val startOffset: Long
                        val totalBytes: Long

                        when {
                            code == HTTP_PARTIAL_CONTENT && useRange -> {
                                val parsed = parseContentRange(contentRangeHeader)
                                val savedEtag = meta?.etag
                                val etagMismatch = !savedEtag.isNullOrBlank() &&
                                    !responseEtag.isNullOrBlank() &&
                                    savedEtag != responseEtag

                                if (parsed != null && parsed.start == 0L && !etagMismatch) {
                                    Timber.i(
                                        "event=tts_download_range_fallback file=%s reason=206_from_zero previousOffset=%d",
                                        fileLabel,
                                        currentOffset
                                    )
                                    rangeFallbackOccurred = true
                                    appendMode = false
                                    startOffset = 0L
                                    totalBytes = parsed.total
                                        ?: body.contentLength().takeIf { it > 0L }
                                        ?: expectedApproxBytes
                                } else if (parsed == null || parsed.start != currentOffset || etagMismatch) {
                                    Timber.w(
                                        "event=tts_download_range_fallback file=%s reason=invalid_206_range previousOffset=%d contentRange=%s etagMismatch=%s",
                                        fileLabel,
                                        currentOffset,
                                        contentRangeHeader ?: "none",
                                        etagMismatch
                                    )
                                    deletePartFiles(partFile, metaFile)
                                    meta = null
                                    rangeFallbackOccurred = true
                                    forceFullDownload = true
                                    onProgress(
                                        FileDownloadProgress(
                                            phase = TtsDownloadPhase.CONNECTING,
                                            bytesDownloaded = 0L,
                                            totalBytes = expectedApproxBytes,
                                            speedBytesPerSec = 0L,
                                            isResuming = false
                                        )
                                    )
                                    continue
                                } else {
                                    appendMode = true
                                    startOffset = currentOffset
                                    totalBytes = parsed.total
                                        ?: body.contentLength().takeIf { it > 0L }?.let { currentOffset + it }
                                        ?: knownTotalBytes
                                }
                            }
                            code == HTTP_OK -> {
                                if (useRange) {
                                    rangeFallbackOccurred = true
                                    Timber.i(
                                        "event=tts_download_range_fallback file=%s reason=http_200_full_response previousOffset=%d totalBytes=%d",
                                        fileLabel,
                                        currentOffset,
                                        body.contentLength().takeIf { it > 0L } ?: expectedApproxBytes
                                    )
                                }
                                appendMode = false
                                startOffset = 0L
                                totalBytes = body.contentLength().takeIf { it > 0L } ?: expectedApproxBytes
                            }
                            else -> {
                                // Unexpected 2xx (e.g. 206 when Range wasn't sent)
                                val parsed = parseContentRange(contentRangeHeader)
                                appendMode = false
                                startOffset = 0L
                                totalBytes = parsed?.total
                                    ?: body.contentLength().takeIf { it > 0L }
                                    ?: expectedApproxBytes
                            }
                        }

                        knownTotalBytes = totalBytes
                        forceFullDownload = false
                        meta = PartMetadata(
                            url = url,
                            etag = responseEtag ?: meta?.etag,
                            lastModified = responseLastModified ?: meta?.lastModified,
                            totalBytes = totalBytes,
                            ownerPackId = ownerPackId ?: meta?.ownerPackId,
                            updatedAtMillis = clockMillis()
                        )
                        writeMeta(metaFile, meta)

                        Timber.i(
                            "event=tts_download_connected file=%s httpCode=%d rangeRequested=%s append=%s offsetBytes=%d totalBytes=%d connectMs=%d",
                            fileLabel,
                            code,
                            useRange,
                            appendMode,
                            startOffset,
                            totalBytes,
                            connectMs
                        )

                        if (rangeFallbackOccurred && !appendMode) {
                            onProgress(
                                FileDownloadProgress(
                                    phase = TtsDownloadPhase.DOWNLOADING,
                                    bytesDownloaded = 0L,
                                    totalBytes = totalBytes,
                                    speedBytesPerSec = 0L,
                                    isResuming = false
                                )
                            )
                        }

                        val expectedEndBytes = body.contentLength()
                            .takeIf { it > 0L }
                            ?.let { startOffset + it }
                            ?: -1L

                        var downloaded = startOffset
                        var lastEmitTimeMs = clockMillis()
                        var lastEmitBytes = downloaded
                        var smoothedSpeed = 0L
                        var emittedFirstChunk = false

                        body.byteStream().use { input ->
                            FileOutputStream(partFile, appendMode).use { output ->
                                val buffer = ByteArray(IO_BUFFER_SIZE)
                                while (true) {
                                    if (cancellation.isStopped) {
                                        output.flush()
                                        throw CancellationException("Download stopped (${cancellation.stopReason})")
                                    }
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue

                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    bytesWrittenThisAttempt += read

                                    val now = clockMillis()
                                    val elapsedMs = now - lastEmitTimeMs
                                    if (!emittedFirstChunk || elapsedMs >= progressIntervalMs) {
                                        emittedFirstChunk = true
                                        if (elapsedMs > 0L) {
                                            val deltaBytes = (downloaded - lastEmitBytes).coerceAtLeast(0L)
                                            val instantSpeed = (deltaBytes * 1000L) / elapsedMs
                                            smoothedSpeed = if (smoothedSpeed == 0L) {
                                                instantSpeed
                                            } else {
                                                (smoothedSpeed * 7L + instantSpeed * 3L) / 10L
                                            }
                                            lastEmitTimeMs = now
                                            lastEmitBytes = downloaded
                                        }
                                        onProgress(
                                            FileDownloadProgress(
                                                phase = TtsDownloadPhase.DOWNLOADING,
                                                bytesDownloaded = downloaded,
                                                totalBytes = totalBytes.coerceAtLeast(downloaded),
                                                speedBytesPerSec = smoothedSpeed,
                                                isResuming = appendMode
                                            )
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }

                        if (expectedEndBytes > 0L && downloaded < expectedEndBytes) {
                            throw EOFException(
                                "Connection closed early ($downloaded / $expectedEndBytes bytes)"
                            )
                        }

                        val finalTotal = totalBytes.coerceAtLeast(downloaded)
                        onProgress(
                            FileDownloadProgress(
                                phase = TtsDownloadPhase.DOWNLOADING,
                                bytesDownloaded = downloaded,
                                totalBytes = finalTotal,
                                speedBytesPerSec = smoothedSpeed,
                                isResuming = appendMode
                            )
                        )
                        break
                    }
                } finally {
                    cancellation.clearCall(call)
                }
            } catch (t: Throwable) {
                if (cancellation.isStopped || t is CancellationException) {
                    throw CancellationException("Download stopped (${cancellation.stopReason})")
                }

                val (failureKind, retryable) = classifyFailure(t)
                if (bytesWrittenThisAttempt > 0L) {
                    consecutiveFailures = 0
                }
                consecutiveFailures++
                totalRetries++

                val persistedBytes = if (partFile.isFile) partFile.length() else 0L
                val canRetry = retryable &&
                    consecutiveFailures <= maxConsecutiveRetries &&
                    totalRetries <= maxTotalRetries

                if (!canRetry) {
                    throw TtsDownloadException(
                        kind = failureKind,
                        message = buildReadableError(failureKind, t),
                        httpCode = (t as? TtsDownloadException)?.httpCode,
                        bytesDownloaded = persistedBytes,
                        cause = t
                    )
                }

                val backoffMs = retryBackoffMillis(consecutiveFailures)
                Timber.w(
                    t,
                    "event=tts_download_retry file=%s attempt=%d maxAttempts=%d offsetBytes=%d backoffMs=%d kind=%s",
                    fileLabel,
                    consecutiveFailures,
                    maxConsecutiveRetries,
                    persistedBytes,
                    backoffMs,
                    failureKind
                )
                onProgress(
                    FileDownloadProgress(
                        phase = TtsDownloadPhase.RECONNECTING,
                        bytesDownloaded = persistedBytes,
                        totalBytes = knownTotalBytes.coerceAtLeast(persistedBytes),
                        speedBytesPerSec = 0L,
                        retryAttempt = consecutiveFailures,
                        maxRetryAttempts = maxConsecutiveRetries,
                        isResuming = persistedBytes > 0L
                    )
                )
                delayFn(backoffMs)
            }
        }

        if (cancellation.isStopped) {
            throw CancellationException("Download stopped (${cancellation.stopReason})")
        }
        onVerifying()
        val actualSha = computeSha256(partFile)
        val finalBytes = partFile.length()
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
            Timber.e(
                "event=tts_download_sha256_mismatch file=%s expected=%s actual=%s bytes=%d",
                fileLabel,
                expectedSha256.take(12),
                actualSha.take(12),
                finalBytes
            )
            deletePartFiles(partFile, metaFile)
            throw TtsDownloadException(
                kind = TtsDownloadFailureKind.INTEGRITY_MISMATCH,
                message = "SHA-256 verification failed for $fileLabel.",
                bytesDownloaded = 0L
            )
        }

        val elapsedMs = (clockMillis() - downloadStartedMs).coerceAtLeast(1L)
        val newlyTransferred = (finalBytes - initialResumedBytes).coerceAtLeast(0L)
        val avgSpeed = (newlyTransferred * 1000L) / elapsedMs
        Timber.i(
            "event=tts_download_file_completed file=%s bytes=%d resumedFrom=%d rangeFallback=%s elapsedMs=%d avgBytesPerSec=%d",
            fileLabel,
            finalBytes,
            initialResumedBytes,
            rangeFallbackOccurred,
            elapsedMs,
            avgSpeed
        )
        return DownloadFileResult(
            file = partFile,
            totalBytes = finalBytes,
            sha256 = actualSha,
            resumedFromBytes = initialResumedBytes,
            rangeFallbackOccurred = rangeFallbackOccurred
        )
    }

    private fun classifyFailure(t: Throwable): Pair<TtsDownloadFailureKind, Boolean> = when (t) {
        is TtsDownloadException -> {
            val retryable = t.kind == TtsDownloadFailureKind.HTTP_ERROR &&
                t.httpCode in RETRYABLE_HTTP_CODES
            t.kind to retryable
        }
        is UnknownHostException -> TtsDownloadFailureKind.NETWORK_UNAVAILABLE to false
        is SocketTimeoutException -> TtsDownloadFailureKind.TIMEOUT to true
        is InterruptedIOException -> {
            val isTimeout = t.message?.contains("timeout", ignoreCase = true) == true
            val kind = if (isTimeout) TtsDownloadFailureKind.TIMEOUT else TtsDownloadFailureKind.IO_ERROR
            kind to true
        }
        is ConnectException,
        is SocketException,
        is EOFException,
        is SSLException,
        is ProtocolException -> TtsDownloadFailureKind.IO_ERROR to true
        is IOException -> TtsDownloadFailureKind.IO_ERROR to true
        else -> TtsDownloadFailureKind.UNKNOWN to false
    }

    private fun buildReadableError(kind: TtsDownloadFailureKind, t: Throwable): String {
        val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
        return when (kind) {
            TtsDownloadFailureKind.NETWORK_UNAVAILABLE -> "Network unavailable ($detail)"
            TtsDownloadFailureKind.TIMEOUT -> "Connection timed out ($detail)"
            TtsDownloadFailureKind.HTTP_ERROR -> detail
            TtsDownloadFailureKind.IO_ERROR -> "Network interrupted ($detail)"
            TtsDownloadFailureKind.INTEGRITY_MISMATCH -> detail
            TtsDownloadFailureKind.EXTRACTION_ERROR -> detail
            TtsDownloadFailureKind.UNKNOWN -> detail
        }
    }

    companion object {
        private const val IO_BUFFER_SIZE = 16 * 1024
        private const val DEFAULT_PROGRESS_INTERVAL_MS = 200L
        private const val DEFAULT_MAX_CONSECUTIVE_RETRIES = 3
        private const val DEFAULT_MAX_TOTAL_RETRIES = 8
        private const val BASE_RETRY_BACKOFF_MS = 1_000L
        private const val MAX_RETRY_BACKOFF_MS = 8_000L

        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416

        private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
        private val CONTENT_RANGE_REGEX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
        private val CONTENT_RANGE_UNSATISFIED_REGEX = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

        internal fun parseContentRange(header: String?): ParsedContentRange? {
            val trimmed = header?.trim() ?: return null
            CONTENT_RANGE_REGEX.matchEntire(trimmed)?.let { match ->
                val start = match.groupValues[1].toLongOrNull() ?: return null
                val end = match.groupValues[2].toLongOrNull() ?: return null
                val totalRaw = match.groupValues[3]
                val total = if (totalRaw == "*") null else totalRaw.toLongOrNull()
                return ParsedContentRange(start = start, end = end, total = total)
            }
            CONTENT_RANGE_UNSATISFIED_REGEX.matchEntire(trimmed)?.let { match ->
                val total = match.groupValues[1].toLongOrNull() ?: return null
                return ParsedContentRange(start = null, end = null, total = total)
            }
            return null
        }

        internal fun readMeta(metaFile: File): PartMetadata? {
            if (!metaFile.isFile) return null
            return runCatching {
                val json = JSONObject(metaFile.readText())
                val url = json.optString("url", "")
                if (url.isBlank()) return null
                PartMetadata(
                    url = url,
                    etag = json.optString("etag", "").ifBlank { null },
                    lastModified = json.optString("lastModified", "").ifBlank { null },
                    totalBytes = json.optLong("totalBytes", -1L),
                    ownerPackId = json.optString("ownerPackId", "").ifBlank { null },
                    updatedAtMillis = json.optLong("updatedAtMillis", 0L)
                )
            }.onFailure {
                Timber.w(it, "event=tts_download_meta_parse_failed file=%s", metaFile.name)
            }.getOrNull()
        }

        internal fun writeMeta(metaFile: File, meta: PartMetadata) {
            runCatching {
                metaFile.parentFile?.mkdirs()
                val json = JSONObject().apply {
                    put("url", meta.url)
                    meta.etag?.let { put("etag", it) }
                    meta.lastModified?.let { put("lastModified", it) }
                    put("totalBytes", meta.totalBytes)
                    meta.ownerPackId?.let { put("ownerPackId", it) }
                    put("updatedAtMillis", meta.updatedAtMillis)
                }
                val tmp = File(metaFile.parentFile, "${metaFile.name}.tmp")
                tmp.writeText(json.toString())
                if (!tmp.renameTo(metaFile)) {
                    metaFile.writeText(json.toString())
                    tmp.delete()
                }
            }.onFailure {
                Timber.w(it, "event=tts_download_meta_write_failed file=%s", metaFile.name)
            }
        }

        internal fun deletePartFiles(partFile: File, metaFile: File) {
            runCatching { if (partFile.exists()) partFile.delete() }
            runCatching { if (metaFile.exists()) metaFile.delete() }
        }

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
    }
}
