package dev.ian.noticlaw.ai.local

import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout

data class ModelHealthCheckPass(
    val durationMillis: Long,
    val responsePreview: String,
    val parsedResult: AnalysisResult,
    val backendName: String?,
    val backendFallbackReason: String?
)

data class ModelHealthCheckResult(
    val coldRun: ModelHealthCheckPass,
    val warmRun: ModelHealthCheckPass,
    val businessTimeoutMillis: Long
) {
    val coldRunWithinBudget: Boolean
        get() = coldRun.durationMillis <= businessTimeoutMillis

    val warmRunWithinBudget: Boolean
        get() = warmRun.durationMillis <= businessTimeoutMillis
}

class ModelHealthChecker(
    private val engine: LiteRtEngine,
    private val responseParser: ModelResponseParser = ModelResponseParser(),
    private val testTimeoutMillis: Long = DEFAULT_TEST_TIMEOUT_MILLIS,
    private val businessTimeoutMillis: Long = DEFAULT_BUSINESS_TIMEOUT_MILLIS,
    private val clockNanos: () -> Long = System::nanoTime
) {
    suspend fun run(): ModelHealthCheckResult {
        check(engine.isReady) { "No compatible local model has been imported." }
        return ModelHealthCheckResult(
            coldRun = runPass("Cold"),
            warmRun = runPass("Warm"),
            businessTimeoutMillis = businessTimeoutMillis
        )
    }

    private suspend fun runPass(label: String): ModelHealthCheckPass {
        val startedAt = clockNanos()
        val generation = try {
            withTimeout(testTimeoutMillis) {
                engine.generateHealthCheck(HEALTH_CHECK_PROMPT)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            throw IllegalStateException(
                "$label model test failed: ${failure.message ?: failure.javaClass.simpleName}",
                failure
            )
        }
        val response = generation.output
        val durationMillis = (clockNanos() - startedAt) / NANOS_PER_MILLISECOND
        val parsedResult = try {
            responseParser.parse(response)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            val preview = response
                .replace('\n', ' ')
                .take(MAX_FAILURE_PREVIEW_CHARS)
            val diagnosticSuffix = generation.diagnostics
                ?.takeIf { it.isNotBlank() }
                ?.let { "\n[diag] $it" }
                .orEmpty()
            throw IllegalStateException(
                "$label model output could not be parsed: " +
                    "${failure.message ?: failure.javaClass.simpleName} output=\"$preview\"$diagnosticSuffix",
                failure
            )
        }
        return ModelHealthCheckPass(
            durationMillis = durationMillis,
            responsePreview = response.take(MAX_RESPONSE_PREVIEW_CHARS),
            parsedResult = parsedResult,
            backendName = engine.activeBackendName,
            backendFallbackReason = engine.backendFallbackReason
        )
    }

    companion object {
        const val DEFAULT_TEST_TIMEOUT_MILLIS = 120_000L
        const val DEFAULT_BUSINESS_TIMEOUT_MILLIS = InferenceScheduler.BUSINESS_TIMEOUT_MILLIS
        private const val NANOS_PER_MILLISECOND = 1_000_000L
        private const val MAX_RESPONSE_PREVIEW_CHARS = 2_000
        private const val MAX_FAILURE_PREVIEW_CHARS = 300
        private val HEALTH_CHECK_PROMPT = """
            This is a local model health check. Do not think, do not use <think> tags, output only the answer.
            Return exactly four lines matching this example:
            PRIORITY: NORMAL
            SUMMARY: Local model health check completed
            CONFIDENCE: 1.0
            REASON: The model can follow the required output format
            Output only those four lines now.
        """.trimIndent()
    }
}
