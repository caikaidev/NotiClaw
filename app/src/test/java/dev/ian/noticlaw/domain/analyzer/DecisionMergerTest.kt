package dev.ian.noticlaw.domain.analyzer

import dev.ian.noticlaw.domain.notification.ObservationStatus
import dev.ian.noticlaw.domain.rules.RuleDecision
import dev.ian.noticlaw.testNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DecisionMergerTest {
    @Test
    fun redactedNotificationFailsOpenWithoutCallingModel() {
        val decision = DecisionMerger().merge(
            notification = testNotification(status = ObservationStatus.REDACTED),
            ruleDecision = RuleDecision.NoMatch,
            modelResult = null
        )

        assertEquals(Priority.NORMAL, decision.priority)
        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertNotNull(decision.fallbackReason)
    }

    @Test
    fun modelLowIsKeptUntilAutoDismissIsExplicitlyEnabled() {
        val decision = DecisionMerger().merge(
            notification = testNotification(status = ObservationStatus.COMPLETE),
            ruleDecision = RuleDecision.NoMatch,
            modelResult = Result.success(
                AnalysisResult(
                    priority = Priority.LOW,
                    summary = "Promotion",
                    confidence = 0.9f,
                    reason = "Marketing content",
                    source = DecisionSource.LOCAL_MODEL
                )
            )
        )

        assertEquals(Priority.LOW, decision.priority)
        assertEquals(ActionDirective.KEEP, decision.action)
    }

    @Test
    fun explicitLowCannotDismissPartiallyObservedNotification() {
        val decision = DecisionMerger(allowModelAutoDismiss = true).merge(
            notification = testNotification(status = ObservationStatus.PARTIAL),
            ruleDecision = RuleDecision.Matched(
                ruleId = "low",
                priority = Priority.LOW,
                reason = "Explicit low rule"
            ),
            modelResult = null
        )

        assertEquals(DecisionSource.HARD_RULE, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
    }

    @Test
    fun analyzerFailureFailsOpen() {
        val decision = DecisionMerger().merge(
            notification = testNotification(),
            ruleDecision = RuleDecision.NoMatch,
            modelResult = Result.failure(IllegalStateException("model unavailable"))
        )

        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals("model unavailable", decision.fallbackReason)
    }
}
