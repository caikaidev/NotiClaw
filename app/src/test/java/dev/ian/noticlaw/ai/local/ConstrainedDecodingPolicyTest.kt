package dev.ian.noticlaw.ai.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstrainedDecodingPolicyTest {
    @Test
    fun detectsLlGuidanceCommitTokenAndParserTooComplexErrors() {
        val failure = IllegalStateException(
            "Failed to call nativeSendMessage: INTERNAL: Failed to commit token: " +
                "Parser Error: token \":\" doesn't satisfy the grammar; " +
                "forced bytes: got ' '; applying ':'\n" +
                "Stop: ParserTooComplex\n" +
                "</state><grammar>\n</grammar>"
        )

        assertTrue(ConstrainedDecodingPolicy.isConstrainedDecodingFailure(failure))
    }

    @Test
    fun detectsConstrainedDecodingErrorInNestedCause() {
        val wrapped = RuntimeException(
            "generation failed",
            IllegalStateException("LLGuidance constraint provider error")
        )

        assertTrue(ConstrainedDecodingPolicy.isConstrainedDecodingFailure(wrapped))
    }

    @Test
    fun ignoresBackendInitializationAndTimeoutErrors() {
        val gpuError = IllegalStateException("Failed to initialize OpenCL GPU delegate")
        val timeoutError = IllegalStateException("Timed out waiting for 30000 ms")

        assertFalse(ConstrainedDecodingPolicy.isConstrainedDecodingFailure(gpuError))
        assertFalse(ConstrainedDecodingPolicy.isConstrainedDecodingFailure(timeoutError))
    }

    @Test
    fun analysisRegexMatchesStandardFourLineOutputWithoutLargeBoundedQuantifiers() {
        val regex = Regex(ConstrainedDecodingPolicy.ANALYSIS_RESPONSE_REGEX)
        val valid = listOf(
            "PRIORITY: NORMAL",
            "SUMMARY: Local model health check completed",
            "CONFIDENCE: 1.0",
            "REASON: The model can follow the required output format"
        ).joinToString("\n")

        assertTrue(regex.matches(valid))
        assertTrue(ConstrainedDecodingPolicy.isUsableConstrainedAnalysisOutput(valid))
        assertFalse(
            ConstrainedDecodingPolicy.isUsableConstrainedAnalysisOutput(
                "The model can follow the required output format"
            )
        )
        assertFalse(ConstrainedDecodingPolicy.ANALYSIS_RESPONSE_REGEX.contains("{1,120}"))
        assertFalse(ConstrainedDecodingPolicy.ANALYSIS_RESPONSE_REGEX.contains("{1,200}"))
    }
}
