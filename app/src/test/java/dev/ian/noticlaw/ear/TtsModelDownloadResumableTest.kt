package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsLexiconSpec
import dev.ian.noticlaw.domain.ear.TtsModelPackSpec
import dev.ian.noticlaw.domain.ear.TtsModelTier
import dev.ian.noticlaw.ui.settings.formatDownloadSize
import dev.ian.noticlaw.ui.settings.formatDownloadSpeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class TtsModelDownloadResumableTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var testScope: CoroutineScope

    private lateinit var lexiconBytes: ByteArray
    private lateinit var lexiconSha256: String
    private lateinit var archiveBytes: ByteArray
    private lateinit var archiveSha256: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        lexiconBytes = buildLexiconBytes(targetSize = 48 * 1024)
        lexiconSha256 = sha256Hex(lexiconBytes)

        val baseSpec = EarTtsCatalog.LIGHTWEIGHT
        archiveBytes = buildValidZipArchive(baseSpec, payloadBytes = 128 * 1024)
        archiveSha256 = sha256Hex(archiveBytes)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        server.shutdown()
    }

    @Test
    fun startDownloadImmediatelyEmitsConnectingStateBeforeServerResponds() = runBlocking {
        val root = tempFolder.newFolder("immediate_feedback")
        val releaseServer = CountDownLatch(1)
        val serverReached = CountDownLatch(1)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                serverReached.countDown()
                releaseServer.await(5, TimeUnit.SECONDS)
                return when (request.path) {
                    "/lexicon.txt" -> fullResponse(lexiconBytes, etag = "\"lex-1\"")
                    "/pack.zip" -> fullResponse(archiveBytes, etag = "\"pack-1\"")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val manager = createManager(root)
        val job = manager.startDownload(TtsModelTier.LIGHTWEIGHT)

        // Immediately after startDownload returns (before server responds), UI must already see CONNECTING.
        val immediate = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected immediate Downloading state, got $immediate", immediate is TtsPackInstallState.Downloading)
        val dl = immediate as TtsPackInstallState.Downloading
        assertEquals(TtsDownloadPhase.CONNECTING, dl.phase)
        assertEquals(0L, dl.bytesDownloaded)
        assertTrue("Expected positive approximate total bytes", dl.totalBytes > 0L)
        assertEquals(0f, dl.progress, 0.0001f)
        assertEquals(0L, dl.speedBytesPerSec)

        assertTrue("Expected HTTP request to reach server", serverReached.await(5, TimeUnit.SECONDS))
        releaseServer.countDown()
        job.join()

        val finalState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Ready state, got $finalState", finalState is TtsPackInstallState.Ready)
        assertNotNull(manager.resolveVerifiedModel(TtsModelTier.LIGHTWEIGHT))
    }

    @Test
    fun freshDownloadHasMonotonicCombinedProgressAcrossLexiconAndArchive() = runBlocking {
        val root = tempFolder.newFolder("monotonic_progress")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/lexicon.txt" -> fullResponse(lexiconBytes, etag = "\"lex-1\"")
                "/pack.zip" -> fullResponse(archiveBytes, etag = "\"pack-1\"")
                else -> MockResponse().setResponseCode(404)
            }
        }

        val manager = createManager(root, progressIntervalMs = 0L)
        val observedStates = CopyOnWriteArrayList<TtsPackInstallState>()
        val collector = launch(Dispatchers.Unconfined) {
            manager.packStates.collect { map ->
                map[TtsModelTier.LIGHTWEIGHT]?.let { observedStates += it }
            }
        }

        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        collector.cancel()

        assertTrue("Expected download success, got $result", result.isSuccess)

        val downloadingStates = observedStates.filterIsInstance<TtsPackInstallState.Downloading>()
        assertTrue("Expected multiple downloading progress emissions", downloadingStates.size >= 3)
        assertEquals(TtsDownloadPhase.CONNECTING, downloadingStates.first().phase)

        var previousProgress = -1f
        var previousBytes = -1L
        downloadingStates.forEach { state ->
            assertTrue(
                "Progress regressed from $previousProgress to ${state.progress}",
                state.progress + 0.0001f >= previousProgress
            )
            assertTrue(
                "Downloaded bytes regressed from $previousBytes to ${state.bytesDownloaded}",
                state.bytesDownloaded >= previousBytes
            )
            previousProgress = state.progress
            previousBytes = state.bytesDownloaded
        }

        assertTrue(
            "Expected Verifying state before Ready",
            observedStates.any { it is TtsPackInstallState.Verifying }
        )
        assertTrue(
            "Expected final state Ready",
            manager.packStates.value[TtsModelTier.LIGHTWEIGHT] is TtsPackInstallState.Ready
        )

        val spec = testPackSpec()
        assertFalse("Archive .part must be cleaned up after activation", manager.archivePartFile(spec).exists())
        assertFalse("Archive .part.meta must be cleaned up after activation", manager.archiveMetaFile(spec).exists())
    }

    @Test
    fun pauseAndResumeUsesHttpRange206AndVerifiesFullSha256() = runBlocking {
        val root = tempFolder.newFolder("pause_resume")
        installPreVerifiedLexicon(root)

        val rangeRequests = CopyOnWriteArrayList<RecordedRequest>()
        val firstChunkSent = CountDownLatch(1)
        val allowFinishOrClose = CountDownLatch(1)
        val requestCounter = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/pack.zip") return MockResponse().setResponseCode(404)
                rangeRequests += request
                val attempt = requestCounter.incrementAndGet()
                return if (attempt == 1) {
                    // Drip slowly so we can pause cleanly after the first chunk is persisted.
                    val response = MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"pack-etag-v1\"")
                        .addHeader("Accept-Ranges", "bytes")
                        .setBody(Buffer().write(archiveBytes))
                        .throttleBody(32 * 1024L, 250, TimeUnit.MILLISECONDS)
                    firstChunkSent.countDown()
                    response
                } else {
                    rangeAwareResponse(request, archiveBytes, etag = "\"pack-etag-v1\"")
                }
            }
        }

        val manager = createManager(root, progressIntervalMs = 0L)
        val job1 = manager.startDownload(TtsModelTier.LIGHTWEIGHT)
        assertTrue(firstChunkSent.await(5, TimeUnit.SECONDS))

        // Wait until at least 16 KB has been persisted to disk before pausing.
        val spec = testPackSpec()
        val partFile = manager.archivePartFile(spec)
        waitUntil(timeoutMs = 5_000L) {
            partFile.isFile && partFile.length() >= 16 * 1024L
        }

        manager.pauseDownload(TtsModelTier.LIGHTWEIGHT)
        job1.join()
        allowFinishOrClose.countDown()

        val pausedState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Paused state, got $pausedState", pausedState is TtsPackInstallState.Paused)
        val paused = pausedState as TtsPackInstallState.Paused
        assertFalse(paused.cancelledByUser)
        assertTrue("Expected persisted partial bytes > 0", paused.bytesDownloaded > 0L)
        assertTrue("Expected persisted .part file", partFile.isFile && partFile.length() == paused.bytesDownloaded)
        val offsetBeforeResume = partFile.length()

        // Resume download and verify immediate RESUMING phase before network completes.
        val job2 = manager.startDownload(TtsModelTier.LIGHTWEIGHT)
        val resumedInitial = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        if (resumedInitial is TtsPackInstallState.Downloading) {
            assertTrue("Expected isResuming=true when resuming", resumedInitial.isResuming)
        }
        job2.join()

        assertTrue("Expected at least 2 requests", rangeRequests.size >= 2)
        val secondReq = rangeRequests[1]
        assertEquals("bytes=$offsetBeforeResume-", secondReq.getHeader("Range"))
        assertEquals("\"pack-etag-v1\"", secondReq.getHeader("If-Range"))
        assertEquals("identity", secondReq.getHeader("Accept-Encoding"))

        val finalState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Ready after resume, got $finalState", finalState is TtsPackInstallState.Ready)
        assertEquals(archiveSha256, (finalState as TtsPackInstallState.Ready).verifiedSha256)
        assertNotNull(manager.resolveVerifiedModel(TtsModelTier.LIGHTWEIGHT))
    }

    @Test
    fun cancelPreservesPartFileAndSubsequentDownloadResumes() = runBlocking {
        val root = tempFolder.newFolder("cancel_resume")
        installPreVerifiedLexicon(root)

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val requestCounter = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/pack.zip") return MockResponse().setResponseCode(404)
                requests += request
                return if (requestCounter.incrementAndGet() == 1) {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("ETag", "\"pack-cancel\"")
                        .setBody(Buffer().write(archiveBytes))
                        .throttleBody(32 * 1024L, 250, TimeUnit.MILLISECONDS)
                } else {
                    rangeAwareResponse(request, archiveBytes, etag = "\"pack-cancel\"")
                }
            }
        }

        val manager = createManager(root, progressIntervalMs = 0L)
        val spec = testPackSpec()
        val partFile = manager.archivePartFile(spec)

        val job1 = manager.startDownload(TtsModelTier.LIGHTWEIGHT)
        waitUntil(timeoutMs = 5_000L) {
            partFile.isFile && partFile.length() >= 16 * 1024L
        }

        manager.cancelDownload(TtsModelTier.LIGHTWEIGHT)
        job1.join()

        val cancelledState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Paused(cancelledByUser=true), got $cancelledState", cancelledState is TtsPackInstallState.Paused)
        assertTrue((cancelledState as TtsPackInstallState.Paused).cancelledByUser)
        val savedOffset = partFile.length()
        assertTrue("Cancel must keep .part file for resume", savedOffset > 0L)

        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected resume after cancel to succeed, got $result", result.isSuccess)
        assertEquals("bytes=$savedOffset-", requests[1].getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun processKillRecoveryRestoresPausedStateFromDiskAndResumesViaRange() = runBlocking {
        val root = tempFolder.newFolder("process_kill")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val splitPoint = archiveBytes.size / 2
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        val metaFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_META_SUFFIX}")
        partFile.writeBytes(archiveBytes.copyOfRange(0, splitPoint))
        ResumableFileDownloader.writeMeta(
            metaFile,
            PartMetadata(
                url = spec.downloadUrl,
                etag = "\"killed-etag\"",
                lastModified = null,
                totalBytes = archiveBytes.size.toLong(),
                ownerPackId = spec.packId,
                updatedAtMillis = 1_000L
            )
        )

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return rangeAwareResponse(request, archiveBytes, etag = "\"killed-etag\"")
            }
        }

        // Fresh TtsModelManager simulates cold app restart after process kill.
        val recoveredManager = createManager(root)
        val initialState = recoveredManager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Paused state discovered from .part, got $initialState", initialState is TtsPackInstallState.Paused)
        val paused = initialState as TtsPackInstallState.Paused
        assertEquals(splitPoint.toLong(), paused.bytesDownloaded)
        assertEquals(archiveBytes.size.toLong(), paused.totalBytes)
        assertTrue(paused.progress in 0.45f..0.55f)

        val result = recoveredManager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected resume after process kill to succeed", result.isSuccess)
        assertEquals(1, requests.size)
        assertEquals("bytes=$splitPoint-", requests[0].getHeader("Range"))
        assertEquals("\"killed-etag\"", requests[0].getHeader("If-Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun serverIgnoringRangeReturns200AndFallsBackToFullDownload() = runBlocking {
        val root = tempFolder.newFolder("range_fallback_200")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val partialLen = archiveBytes.size / 3
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        partFile.writeBytes(archiveBytes.copyOfRange(0, partialLen))

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                // Server does not support Range: returns 200 OK with full archive body.
                return fullResponse(archiveBytes, etag = "\"no-range\"")
            }
        }

        val manager = createManager(root)
        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)

        assertTrue("Expected full fallback download to succeed, got $result", result.isSuccess)
        assertEquals(1, requests.size)
        assertEquals("bytes=$partialLen-", requests[0].getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
        assertTrue(manager.packStates.value[TtsModelTier.LIGHTWEIGHT] is TtsPackInstallState.Ready)
    }

    @Test
    fun http416RangeNotSatisfiableFallsBackToCleanFullDownload() = runBlocking {
        val root = tempFolder.newFolder("range_fallback_416")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        // Write oversized bogus bytes so Range request triggers 416.
        partFile.writeBytes(ByteArray(archiveBytes.size + 4096) { 0x5A })

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val range = request.getHeader("Range")
                return if (range != null) {
                    MockResponse()
                        .setResponseCode(416)
                        .addHeader("Content-Range", "bytes */${archiveBytes.size}")
                } else {
                    fullResponse(archiveBytes, etag = "\"after-416\"")
                }
            }
        }

        val manager = createManager(root)
        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)

        assertTrue("Expected 416 fallback to succeed, got $result", result.isSuccess)
        assertEquals(2, requests.size)
        assertNotNull("First request should attempt Range", requests[0].getHeader("Range"))
        assertNull("Fallback request after 416 must not send Range", requests[1].getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun http416WhenPartAlreadyCompleteVerifiesSha256WithoutRedownload() = runBlocking {
        val root = tempFolder.newFolder("range_416_already_complete")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        partFile.writeBytes(archiveBytes)

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return MockResponse()
                    .setResponseCode(416)
                    .addHeader("Content-Range", "bytes */${archiveBytes.size}")
            }
        }

        val manager = createManager(root)
        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)

        assertTrue("Expected complete .part to activate on 416, got $result", result.isSuccess)
        assertEquals(1, requests.size)
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun invalid206ContentRangeStartFallsBackToFullDownload() = runBlocking {
        val root = tempFolder.newFolder("range_fallback_bad_206")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val offset = archiveBytes.size / 2
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        partFile.writeBytes(archiveBytes.copyOfRange(0, offset))

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return if (request.getHeader("Range") != null) {
                    // Misbehaving server returns mismatched start byte (10 != offset).
                    MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes 10-${archiveBytes.size - 1}/${archiveBytes.size}")
                        .setBody(Buffer().write(archiveBytes.copyOfRange(10, archiveBytes.size)))
                } else {
                    fullResponse(archiveBytes, etag = "\"clean\"")
                }
            }
        }

        val manager = createManager(root)
        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)

        assertTrue("Expected fallback after invalid 206 to succeed, got $result", result.isSuccess)
        assertEquals(2, requests.size)
        assertNull("Fallback retry must omit Range", requests[1].getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun failurePreservesPartAndManualRetryResumesViaRange() = runBlocking {
        val root = tempFolder.newFolder("error_retry_resume")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val splitPoint = archiveBytes.size / 2
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        partFile.writeBytes(archiveBytes.copyOfRange(0, splitPoint))

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val failNext = AtomicInteger(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return if (failNext.getAndDecrement() > 0) {
                    MockResponse().setResponseCode(503)
                } else {
                    rangeAwareResponse(request, archiveBytes, etag = "\"retry-ok\"")
                }
            }
        }

        val manager = createManager(root, maxConsecutiveRetries = 0)
        val firstAttempt = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected first attempt to fail with HTTP 503", firstAttempt.isFailure)

        val errorState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT]
        assertTrue("Expected Error state, got $errorState", errorState is TtsPackInstallState.Error)
        val err = errorState as TtsPackInstallState.Error
        assertEquals(TtsDownloadFailureKind.HTTP_ERROR, err.failureKind)
        assertTrue("Error must keep resumable flag", err.canResume)
        assertEquals(splitPoint.toLong(), err.bytesDownloaded)
        assertTrue(".part must remain on disk after failure", partFile.isFile && partFile.length() == splitPoint.toLong())

        // Manual retry must resume from the preserved .part file.
        val retryResult = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected manual retry to succeed, got $retryResult", retryResult.isSuccess)
        assertEquals("bytes=$splitPoint-", requests[1].getHeader("Range"))
        assertEquals(archiveSha256, retryResult.getOrThrow().manifestSha256)
    }

    @Test
    fun sha256MismatchAfterResumeDeletesCorruptPartAndRetryDownloadsFresh() = runBlocking {
        val root = tempFolder.newFolder("sha_mismatch_resume")
        installPreVerifiedLexicon(root)

        val spec = testPackSpec()
        val splitPoint = archiveBytes.size / 2
        val partFile = File(root, "${spec.archiveFileName}${TtsModelManager.PART_SUFFIX}")
        partFile.writeBytes(archiveBytes.copyOfRange(0, splitPoint))

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val serveCorrupt = AtomicInteger(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return if (serveCorrupt.getAndDecrement() > 0) {
                    val corruptTail = ByteArray(archiveBytes.size - splitPoint) { 0x7F }
                    MockResponse()
                        .setResponseCode(206)
                        .addHeader(
                            "Content-Range",
                            "bytes $splitPoint-${archiveBytes.size - 1}/${archiveBytes.size}"
                        )
                        .setBody(Buffer().write(corruptTail))
                } else {
                    fullResponse(archiveBytes, etag = "\"good\"")
                }
            }
        }

        val manager = createManager(root)
        val failed = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected SHA-256 verification failure", failed.isFailure)

        val errorState = manager.packStates.value[TtsModelTier.LIGHTWEIGHT] as TtsPackInstallState.Error
        assertEquals(TtsDownloadFailureKind.INTEGRITY_MISMATCH, errorState.failureKind)
        assertFalse("Corrupted .part must not be marked resumable", errorState.canResume)
        assertFalse("Corrupted .part must be deleted", partFile.exists())

        val cleanRetry = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected fresh retry after SHA mismatch to succeed", cleanRetry.isSuccess)
        assertNull("Retry after SHA-256 mismatch must download cleanly from byte 0", requests[1].getHeader("Range"))
        assertEquals(archiveSha256, cleanRetry.getOrThrow().manifestSha256)
    }

    @Test
    fun weakNetworkDisconnectAndTimeoutAutoRetryWithResume() = runBlocking {
        val root = tempFolder.newFolder("weak_network_auto_retry")
        installPreVerifiedLexicon(root)

        val firstSplit = archiveBytes.size / 3
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val attempt = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return when (attempt.incrementAndGet()) {
                    1 -> {
                        // Send first 1/3 while advertising full Content-Length, then sever the socket!
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("ETag", "\"weak-etag\"")
                            .setBody(Buffer().write(archiveBytes.copyOfRange(0, firstSplit)))
                            .setHeader("Content-Length", archiveBytes.size.toString())
                            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                    }
                    2 -> {
                        // Simulate silent timeout on weak cellular network.
                        MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                    else -> {
                        // Recover and serve remaining bytes via 206 Partial Content.
                        rangeAwareResponse(request, archiveBytes, etag = "\"weak-etag\"")
                    }
                }
            }
        }

        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(350, TimeUnit.MILLISECONDS)
            .writeTimeout(2, TimeUnit.SECONDS)
            .build()

        val manager = createManager(
            root = root,
            httpClient = fastTimeoutClient,
            maxConsecutiveRetries = 3
        )
        val observedPhases = CopyOnWriteArrayList<TtsDownloadPhase>()
        val collector = launch(Dispatchers.Unconfined) {
            manager.packStates.collect { map ->
                (map[TtsModelTier.LIGHTWEIGHT] as? TtsPackInstallState.Downloading)?.let {
                    observedPhases += it.phase
                }
            }
        }

        val result = manager.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        collector.cancel()

        assertTrue("Expected weak-network auto-retry to succeed, got $result", result.isSuccess)
        assertTrue("Expected RECONNECTING phase during weak-network recovery", TtsDownloadPhase.RECONNECTING in observedPhases)
        assertEquals(3, requests.size)
        assertEquals("bytes=$firstSplit-", requests[1].getHeader("Range"))
        assertEquals("bytes=$firstSplit-", requests[2].getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    @Test
    fun httpsIsRequiredByDefault() = runBlocking {
        val root = tempFolder.newFolder("https_enforced")
        val strictDownloader = ResumableFileDownloader(
            httpClient = OkHttpClient(),
            requireHttps = true
        )
        var threw = false
        try {
            strictDownloader.downloadToPartAndVerify(
                url = "http://example.com/model.tar.bz2",
                partFile = File(root, "model.part"),
                metaFile = File(root, "model.part.meta"),
                expectedSha256 = archiveSha256,
                expectedApproxBytes = 1024L,
                fileLabel = "model.tar.bz2",
                onProgress = {}
            )
        } catch (e: TtsDownloadException) {
            threw = e.message?.contains("HTTPS", ignoreCase = true) == true
        }
        assertTrue("Expected cleartext HTTP download to be rejected when requireHttps=true", threw)
    }

    @Test
    fun parseContentRangeHandlesValidAndInvalidHeaders() {
        val range = ResumableFileDownloader.parseContentRange("bytes 100-199/200")
        assertNotNull(range)
        assertEquals(100L, range!!.start)
        assertEquals(199L, range.end)
        assertEquals(200L, range.total)

        val unknownTotal = ResumableFileDownloader.parseContentRange("bytes 50-99/*")
        assertNotNull(unknownTotal)
        assertEquals(50L, unknownTotal!!.start)
        assertNull(unknownTotal.total)

        val unsatisfied = ResumableFileDownloader.parseContentRange("bytes */1024")
        assertNotNull(unsatisfied)
        assertNull(unsatisfied!!.start)
        assertEquals(1024L, unsatisfied.total)

        assertNull(ResumableFileDownloader.parseContentRange("items 0-10/20"))
        assertNull(ResumableFileDownloader.parseContentRange(null))
    }

    @Test
    fun formatDownloadHelpersRenderReadableSizesAndSpeeds() {
        assertEquals("0.0 MB", formatDownloadSize(0L))
        assertEquals("1.5 MB", formatDownloadSize((1.5 * 1024 * 1024).toLong()))
        assertEquals("0 KB/s", formatDownloadSpeed(0L))
        assertEquals("1 KB/s", formatDownloadSpeed(512L))
        assertEquals("256 KB/s", formatDownloadSpeed(256 * 1024L))
        assertEquals("2.5 MB/s", formatDownloadSpeed((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun progressEmissionsAreThrottledByTimeWindowWhileEmittingFirstAndFinal() = runBlocking {
        val root = tempFolder.newFolder("throttled_progress")
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                fullResponse(archiveBytes, etag = "\"throttle\"")
        }

        // Fixed clock: simulates all chunks arriving within <200ms.
        var fakeTime = 1_000L
        val downloader = ResumableFileDownloader(
            httpClient = OkHttpClient(),
            requireHttps = false,
            progressIntervalMs = 200L,
            clockMillis = { fakeTime }
        )

        val emissions = CopyOnWriteArrayList<FileDownloadProgress>()
        val result = downloader.downloadToPartAndVerify(
            url = server.url("/pack.zip").toString(),
            partFile = File(root, "pack.part"),
            metaFile = File(root, "pack.part.meta"),
            expectedSha256 = archiveSha256,
            expectedApproxBytes = archiveBytes.size.toLong(),
            fileLabel = "pack.zip",
            onProgress = { emissions += it }
        )

        assertEquals(archiveSha256, result.sha256)
        // With >128KB payload and 16KB buffer, unthrottled would emit >= 9 DOWNLOADING events;
        // time-throttled emits only: CONNECTING + first chunk DOWNLOADING + final DOWNLOADING = 3.
        val downloadingEmissions = emissions.filter { it.phase == TtsDownloadPhase.DOWNLOADING }
        assertTrue(
            "Expected throttled DOWNLOADING emissions (<= 3), got ${downloadingEmissions.size}",
            downloadingEmissions.size in 1..3
        )
        assertEquals(archiveBytes.size.toLong(), downloadingEmissions.last().bytesDownloaded)
    }

    @Test
    fun processKillDuringLexiconDownloadRecoversOnlyOwningTierAndResumesLexicon() = runBlocking {
        val root = tempFolder.newFolder("process_kill_lexicon")
        val shared = File(root, EarTtsCatalog.SHARED_ASSET_DIR).apply { mkdirs() }
        val spec = testPackSpec()
        val lexSpec = testLexiconSpec()
        val lexSplit = lexiconBytes.size / 2

        File(shared, "${lexSpec.fileName}${TtsModelManager.PART_SUFFIX}")
            .writeBytes(lexiconBytes.copyOfRange(0, lexSplit))
        ResumableFileDownloader.writeMeta(
            File(shared, "${lexSpec.fileName}${TtsModelManager.PART_META_SUFFIX}"),
            PartMetadata(
                url = lexSpec.downloadUrl,
                etag = "\"lex-kill\"",
                lastModified = null,
                totalBytes = lexiconBytes.size.toLong(),
                ownerPackId = spec.packId,
                updatedAtMillis = 1_000L
            )
        )

        val requests = CopyOnWriteArrayList<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return when (request.path) {
                    "/lexicon.txt" -> rangeAwareResponse(request, lexiconBytes, etag = "\"lex-kill\"")
                    "/pack.zip" -> fullResponse(archiveBytes, etag = "\"pack-after-lex\"")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val recovered = createManager(root)
        val lightState = recovered.packStates.value[TtsModelTier.LIGHTWEIGHT]
        val flagshipState = recovered.packStates.value[TtsModelTier.FLAGSHIP]
        assertTrue("Owning tier should recover as Paused, got $lightState", lightState is TtsPackInstallState.Paused)
        assertEquals(lexSplit.toLong(), (lightState as TtsPackInstallState.Paused).bytesDownloaded)
        assertTrue("Non-owning tier should stay NotInstalled, got $flagshipState", flagshipState is TtsPackInstallState.NotInstalled)

        val result = recovered.downloadVoicePack(TtsModelTier.LIGHTWEIGHT)
        assertTrue("Expected recovery download to succeed, got $result", result.isSuccess)
        val lexReq = requests.first { it.path == "/lexicon.txt" }
        assertEquals("bytes=$lexSplit-", lexReq.getHeader("Range"))
        assertEquals(archiveSha256, result.getOrThrow().manifestSha256)
    }

    private fun testLexiconSpec(): TtsLexiconSpec = EarTtsCatalog.US_ENGLISH_LEXICON.copy(
        downloadUrl = server.url("/lexicon.txt").toString(),
        sha256 = lexiconSha256,
        approximateBytes = lexiconBytes.size.toLong()
    )

    private fun testPackSpec(): TtsModelPackSpec = EarTtsCatalog.LIGHTWEIGHT.copy(
        archiveFileName = "kitten-test.zip",
        downloadUrl = server.url("/pack.zip").toString(),
        archiveSha256 = archiveSha256,
        approximateDownloadBytes = archiveBytes.size.toLong()
    )

    private fun createManager(
        root: File,
        httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build(),
        maxConsecutiveRetries: Int = 3,
        progressIntervalMs: Long = 10L
    ): TtsModelManager {
        val packSpec = testPackSpec()
        val lexSpec = testLexiconSpec()
        val noAssetSource = object : TtsModelAssetSource {
            override fun resolveBundledPack(spec: TtsModelPackSpec): ResolvedTtsModel.AssetPack? = null
        }
        val fakeContext = object : android.content.ContextWrapper(null) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getFilesDir(): File = root.parentFile ?: root
        }
        val downloader = ResumableFileDownloader(
            httpClient = httpClient,
            requireHttps = false,
            maxConsecutiveRetries = maxConsecutiveRetries,
            progressIntervalMs = progressIntervalMs,
            retryBackoffMillis = { 10L }
        )
        return TtsModelManager(
            context = fakeContext,
            assetSource = noAssetSource,
            modelsRootDir = root,
            httpClient = httpClient,
            downloadScope = testScope,
            packSpecProvider = { tier ->
                if (tier == TtsModelTier.LIGHTWEIGHT) packSpec else EarTtsCatalog.FLAGSHIP
            },
            lexiconSpec = lexSpec,
            downloader = downloader,
            ioDispatcher = Dispatchers.IO
        )
    }

    private fun installPreVerifiedLexicon(root: File) {
        val shared = File(root, EarTtsCatalog.SHARED_ASSET_DIR).apply { mkdirs() }
        File(shared, EarTtsCatalog.US_ENGLISH_LEXICON.fileName).writeBytes(lexiconBytes)
        File(shared, "${EarTtsCatalog.US_ENGLISH_LEXICON.fileName}.sha256").writeText(lexiconSha256)
    }

    private fun fullResponse(data: ByteArray, etag: String): MockResponse =
        MockResponse()
            .setResponseCode(200)
            .addHeader("ETag", etag)
            .addHeader("Content-Length", data.size.toString())
            .setBody(Buffer().write(data))

    private fun rangeAwareResponse(
        request: RecordedRequest,
        data: ByteArray,
        etag: String
    ): MockResponse {
        val rangeHeader = request.getHeader("Range")
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val start = rangeHeader.removePrefix("bytes=").substringBefore('-').toIntOrNull()
            if (start != null && start in 0 until data.size) {
                val slice = data.copyOfRange(start, data.size)
                return MockResponse()
                    .setResponseCode(206)
                    .addHeader("ETag", etag)
                    .addHeader("Accept-Ranges", "bytes")
                    .addHeader("Content-Range", "bytes $start-${data.size - 1}/${data.size}")
                    .addHeader("Content-Length", slice.size.toString())
                    .setBody(Buffer().write(slice))
            }
            return MockResponse()
                .setResponseCode(416)
                .addHeader("Content-Range", "bytes */${data.size}")
        }
        return fullResponse(data, etag)
    }

    private fun buildLexiconBytes(targetSize: Int): ByteArray {
        val sb = StringBuilder(targetSize + 64)
        var i = 0
        while (sb.length < targetSize) {
            sb.append("word").append(i++).append(" w ɜː r d\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildValidZipArchive(spec: TtsModelPackSpec, payloadBytes: Int): ByteArray {
        // Use pseudo-random incompressible bytes so the resulting zip is large enough to chunk cleanly.
        val modelData = ByteArray(payloadBytes) { idx -> ((idx * 31 + 17) xor (idx shr 3)).toByte() }
        val voicesData = ByteArray(8 * 1024) { idx -> ((idx * 13 + 7) xor (idx shr 2)).toByte() }
        val tokensData = "a 1\nb 2\nc 3\n".toByteArray(Charsets.UTF_8)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.setLevel(0) // Stored without compression to keep predictable size
            val entries = listOf(
                "${spec.packId}/${spec.modelFileName}" to modelData,
                "${spec.packId}/${spec.voicesFileName}" to voicesData,
                "${spec.packId}/${spec.tokensFileName}" to tokensData
            )
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("Timed out waiting for condition after ${timeoutMs}ms", condition())
    }
}
