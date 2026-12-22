package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.EarTtsCatalog
import dev.ian.noticlaw.domain.ear.TtsModelTier
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class SherpaOnnxTtsEngineTest {

    private class FakeSession(
        override val sampleRate: Int = 24_000,
        private val chunksPerCall: Int = 2,
        private val onRelease: () -> Unit = {}
    ) : NativeTtsSession {
        var released = false
            private set
        var generatedTexts = mutableListOf<String>()
        var generatedSpeeds = mutableListOf<Float>()

        override fun generateWithCallback(
            text: String,
            sid: Int,
            speed: Float,
            onChunk: (FloatArray) -> Boolean
        ) {
            generatedTexts += text
            generatedSpeeds += speed
            for (i in 0 until chunksPerCall) {
                val keepGoing = onChunk(FloatArray(2_400) { 0.1f })
                if (!keepGoing) break
            }
        }

        override fun release() {
            released = true
            onRelease()
        }
    }

    private fun fakeResolved(tier: TtsModelTier): ResolvedTtsModel.LocalFiles {
        val spec = EarTtsCatalog.specFor(tier)
        val dummyDir = File("/tmp/noticlaw-fake-${spec.packId}")
        return ResolvedTtsModel.LocalFiles(
            spec = spec,
            directory = dummyDir,
            modelFile = File(dummyDir, spec.modelFileName),
            voicesFile = File(dummyDir, spec.voicesFileName),
            tokensFile = File(dummyDir, spec.tokensFileName),
            lexiconFile = File(dummyDir, EarTtsCatalog.US_ENGLISH_LEXICON.fileName),
            totalSizeBytes = 1024L,
            manifestSha256 = spec.archiveSha256
        )
    }

    @Test
    fun streamsChunksReusesWarmSessionAndAutoReleasesOnIdle() = runTest {
        val createdCount = AtomicInteger(0)
        val releasedCount = AtomicInteger(0)
        val engine = SherpaOnnxTtsEngine(
            scope = backgroundScope,
            sessionFactory = object : NativeTtsSessionFactory {
                override fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession {
                    createdCount.incrementAndGet()
                    return FakeSession(onRelease = { releasedCount.incrementAndGet() })
                }
            },
            idleTimeoutOverrideMillis = 1_000L,
            workDispatcher = StandardTestDispatcher(testScheduler)
        )

        val light = fakeResolved(TtsModelTier.LIGHTWEIGHT)
        val receivedChunks = mutableListOf<Int>()

        val first = engine.synthesizeChunksStreaming(
            resolved = light,
            chunks = listOf("First sentence.", "Second sentence."),
            speakerId = 1,
            speed = 1.0f,
            shouldContinue = { true },
            onSessionReady = { sr -> sr == 24_000 },
            onPcmChunk = { samples ->
                receivedChunks += samples.size
                true
            }
        )

        assertNotNull(first)
        assertEquals(4, receivedChunks.size)
        assertEquals(400L, first!!.audioDurationMillis)
        assertEquals(1, createdCount.get())
        assertTrue(engine.isLoaded)

        // Second call within idle window reuses the warm native session.
        val second = engine.synthesizeChunksStreaming(
            resolved = light,
            chunks = listOf("Warm call."),
            speakerId = 1,
            speed = 1.0f,
            shouldContinue = { true },
            onSessionReady = { true },
            onPcmChunk = { true }
        )
        assertNotNull(second)
        assertEquals(0L, second!!.coldLoadMillis)
        assertEquals(1, createdCount.get())
        assertEquals(0, releasedCount.get())

        // Advancing past idle timeout automatically frees native TTS RAM.
        advanceTimeBy(1_100L)
        runCurrent()
        assertFalse(engine.isLoaded)
        assertEquals(1, releasedCount.get())
    }

    @Test
    fun releasesImmediatelyOnMemoryPressureAndTierSwitch() = runTest {
        val releasedCount = AtomicInteger(0)
        val engine = SherpaOnnxTtsEngine(
            scope = backgroundScope,
            sessionFactory = object : NativeTtsSessionFactory {
                override fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession =
                    FakeSession(onRelease = { releasedCount.incrementAndGet() })
            },
            idleTimeoutOverrideMillis = 60_000L,
            workDispatcher = StandardTestDispatcher(testScheduler)
        )

        engine.synthesizeChunksStreaming(
            resolved = fakeResolved(TtsModelTier.LIGHTWEIGHT),
            chunks = listOf("Hello."),
            speakerId = 1,
            speed = 1.0f,
            shouldContinue = { true },
            onSessionReady = { true },
            onPcmChunk = { true }
        )
        assertEquals(TtsModelTier.LIGHTWEIGHT, engine.currentLoadedTier)

        // Switching to Flagship frees Lightweight before loading Flagship.
        engine.synthesizeChunksStreaming(
            resolved = fakeResolved(TtsModelTier.FLAGSHIP),
            chunks = listOf("Hello flagship."),
            speakerId = 1,
            speed = 1.0f,
            shouldContinue = { true },
            onSessionReady = { true },
            onPcmChunk = { true }
        )
        assertEquals(TtsModelTier.FLAGSHIP, engine.currentLoadedTier)
        assertEquals(1, releasedCount.get())

        // Memory trim releases TTS immediately to protect the local LLM.
        engine.release("trim_memory_running_moderate")
        assertFalse(engine.isLoaded)
        assertNull(engine.currentLoadedTier)
        assertEquals(2, releasedCount.get())
    }

    @Test
    fun abortsMidStreamWhenHeadphoneUnplugTriggersStop() = runTest {
        val engine = SherpaOnnxTtsEngine(
            scope = backgroundScope,
            sessionFactory = object : NativeTtsSessionFactory {
                override fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession =
                    FakeSession(chunksPerCall = 4)
            },
            idleTimeoutOverrideMillis = 60_000L,
            workDispatcher = StandardTestDispatcher(testScheduler)
        )

        val written = AtomicInteger(0)
        val metrics = engine.synthesizeChunksStreaming(
            resolved = fakeResolved(TtsModelTier.LIGHTWEIGHT),
            chunks = listOf("Sentence one.", "Sentence two."),
            speakerId = 1,
            speed = 1.0f,
            shouldContinue = { written.get() < 1 },
            onSessionReady = { true },
            onPcmChunk = {
                written.incrementAndGet()
                engine.requestAbort()
                false
            }
        )

        assertNull("Aborted playback should not report completed metrics", metrics)
        assertEquals(1, written.get())
    }

    @Test
    fun synthesizesMultiPassLearningSegmentsWithPausesInSingleSession() = runTest {
        val fakeSession = FakeSession(sampleRate = 24_000, chunksPerCall = 1)
        val engine = SherpaOnnxTtsEngine(
            scope = backgroundScope,
            sessionFactory = object : NativeTtsSessionFactory {
                override fun create(resolved: ResolvedTtsModel, numThreads: Int): NativeTtsSession =
                    fakeSession
            },
            idleTimeoutOverrideMillis = 60_000L,
            workDispatcher = StandardTestDispatcher(testScheduler)
        )

        var sessionReadyCount = 0
        var totalSamples = 0L
        val metrics = engine.synthesizeSegmentsStreaming(
            resolved = fakeResolved(TtsModelTier.LIGHTWEIGHT),
            segments = listOf(
                SherpaSynthSegment(chunks = listOf("Your package is ready."), speed = 1.0f, pauseAfterMillis = 500L),
                SherpaSynthSegment(chunks = listOf("Your package is ready."), speed = 0.78f, pauseAfterMillis = 500L),
                SherpaSynthSegment(chunks = listOf("Key phrase: pick up."), speed = 0.78f, pauseAfterMillis = 0L)
            ),
            speakerId = 1,
            shouldContinue = { true },
            onSessionReady = {
                sessionReadyCount++
                true
            },
            onPcmChunk = { samples ->
                totalSamples += samples.size
                true
            }
        )

        assertNotNull(metrics)
        assertEquals("Multi-pass learning must open AudioTrack session once", 1, sessionReadyCount)
        assertEquals(listOf(1.0f, 0.78f, 0.78f), fakeSession.generatedSpeeds)
        // 3 speech chunks (3 * 2400 = 7200) + 2 silence pauses (2 * 12000 = 24000) = 31200 samples (1300ms)
        assertEquals(31_200L, totalSamples)
        assertEquals(1_300L, metrics!!.audioDurationMillis)
    }
}
