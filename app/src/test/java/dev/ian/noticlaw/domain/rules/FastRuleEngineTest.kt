package dev.ian.noticlaw.domain.rules

import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastRuleEngineTest {
    private val engine = FastRuleEngine()

    @Test
    fun firstMatchingExplicitRuleWins() {
        val rules = AnalysisRules(
            deterministicRules = listOf(
                DeterministicRule(
                    id = "promotions",
                    packageName = "com.example.chat",
                    bodyContains = "call me",
                    priority = Priority.HIGH
                )
            )
        )

        val result = engine.evaluate(testNotification(), rules)

        assertTrue(result is RuleDecision.Matched)
        assertEquals(Priority.HIGH, (result as RuleDecision.Matched).priority)
    }

    @Test
    fun unmatchedRuleDoesNotProduceDecision() {
        val rules = AnalysisRules(
            deterministicRules = listOf(
                DeterministicRule(
                    id = "other-app",
                    packageName = "com.other",
                    priority = Priority.LOW
                )
            )
        )

        assertEquals(RuleDecision.NoMatch, engine.evaluate(testNotification(), rules))
    }
}
