package dev.ian.noticlaw.ai.local

import dev.ian.noticlaw.domain.analyzer.Priority
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelResponseParserTest {
    @Test
    fun parsesConstrainedResponse() {
        val result = ModelResponseParser().parse(
            """
                PRIORITY: HIGH
                SUMMARY: Account security alert
                CONFIDENCE: 0.95
                REASON: Immediate action is required
            """.trimIndent()
        )

        assertEquals(Priority.HIGH, result.priority)
        assertEquals(0.95f, result.confidence)
    }

    @Test
    fun ignoresClosedThinkingBlock() {
        val result = ModelResponseParser().parse(
            """
                <think>
                Let me reason about this notification first.
                It mentions PRIORITY: LOW but that is just my reasoning.
                </think>
                PRIORITY: HIGH
                SUMMARY: Account security alert
                CONFIDENCE: 0.9
                REASON: Immediate action is required
            """.trimIndent()
        )

        assertEquals(Priority.HIGH, result.priority)
        assertEquals(0.9f, result.confidence)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsUnterminatedThinkingBlockWithoutAnswer() {
        ModelResponseParser().parse(
            """
                <think>
                Still reasoning when the output budget ran out
            """.trimIndent()
        )
    }

    @Test
    fun parsesMarkdownWrappedAndFullWidthColonResponse() {
        val result = ModelResponseParser().parse(
            """
                - **PRIORITY**: `NORMAL`
                - **SUMMARY:** Local model health check completed
                - **CONFIDENCE**：0.85
                - **REASON**：Matches unconstrained fallback format
            """.trimIndent()
        )

        assertEquals(Priority.NORMAL, result.priority)
        assertEquals("Local model health check completed", result.summary)
        assertEquals(0.85f, result.confidence)
        assertEquals("Matches unconstrained fallback format", result.reason)
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsInvalidPriority() {
        ModelResponseParser().parse(
            """
                PRIORITY: URGENT
                SUMMARY: Invalid
                CONFIDENCE: 0.95
                REASON: Invalid schema
            """.trimIndent()
        )
    }
}
