package dev.ian.noticlaw.ai.local

import dev.ian.noticlaw.domain.analyzer.Priority
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelHealthCheckerTest {
    @Test
    fun reportsColdAndWarmPerformanceAgainstBusinessBudget() = runTest {
        val engine = FakeEngine(
            responses = ArrayDeque(
                listOf(validResponse("cold"), validResponse("warm"))
            )
        )
        val times = ArrayDeque(
            listOf(
                0L,
                25_000_000_000L,
                30_000_000_000L,
                35_000_000_000L
            )
        )

        val result = ModelHealthChecker(
            engine = engine,
            clockNanos = { times.removeFirst() }
        ).run()

        assertEquals(25_000L, result.coldRun.durationMillis)
        assertEquals(5_000L, result.warmRun.durationMillis)
        assertTrue(result.coldRunWithinBudget)
        assertTrue(result.warmRunWithinBudget)
        assertEquals(30_000L, result.businessTimeoutMillis)
        assertEquals(Priority.NORMAL, result.warmRun.parsedResult.priority)
        assertEquals(2, engine.generateCount)
    }

    @Test
    fun treatsThirtySecondsAsWithinBudgetAndLongerRunsAsOverBudget() = runTest {
        val engine = FakeEngine(
            responses = ArrayDeque(
                listOf(validResponse("cold"), validResponse("warm"))
            )
        )
        val times = ArrayDeque(
            listOf(
                0L,
                30_000_000_000L,
                30_000_000_000L,
                60_001_000_000L
            )
        )

        val result = ModelHealthChecker(
            engine = engine,
            clockNanos = { times.removeFirst() }
        ).run()

        assertTrue(result.coldRunWithinBudget)
        assertFalse(result.warmRunWithinBudget)
    }

    @Test
    fun rejectsUnavailableModelBeforeGeneration() = runTest {
        val engine = FakeEngine(
            ready = false,
            responses = ArrayDeque()
        )

        val failure = runCatching {
            ModelHealthChecker(engine).run()
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(0, engine.generateCount)
    }

    @Test
    fun includesDiagnosticsWhenHealthCheckOutputCannotBeParsed() = runTest {
        val engine = FakeEngine(
            responses = ArrayDeque(listOf("The model can follow the required output format")),
            diagnostics = "mode=unconstrained_cached tokens=0->12 chunks=9 channels=none"
        )

        val failure = runCatching {
            ModelHealthChecker(engine).run()
        }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        val message = failure?.message.orEmpty()
        assertTrue(message.contains("output=\"The model can follow the required output format\""))
        assertTrue(message.contains("[diag] mode=unconstrained_cached tokens=0->12 chunks=9 channels=none"))
    }

    private class FakeEngine(
        private val ready: Boolean = true,
        private val responses: ArrayDeque<String>,
        private val diagnostics: String? = null
    ) : LiteRtEngine {
        var generateCount: Int = 0
            private set

        override val isReady: Boolean
            get() = ready

        override suspend fun generate(prompt: String): String {
            generateCount++
            return responses.removeFirst()
        }

        override suspend fun generateHealthCheck(prompt: String): HealthCheckGenerationResult =
            HealthCheckGenerationResult(
                output = generate(prompt),
                diagnostics = diagnostics
            )
    }

    private companion object {
        fun validResponse(label: String): String = """
            PRIORITY: NORMAL
            SUMMARY: $label
            CONFIDENCE: 1.0
            REASON: healthy
        """.trimIndent()
    }
}
