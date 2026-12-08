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
    fun lowConfidenceFallbackPreservesModelConfidence() {
        val decision = DecisionMerger().merge(
            notification = testNotification(),
            ruleDecision = RuleDecision.NoMatch,
            modelResult = Result.success(
                AnalysisResult(
                    priority = Priority.HIGH,
                    summary = null,
                    confidence = 0.2f,
                    reason = "Unsure",
                    source = DecisionSource.LOCAL_MODEL
                )
            )
        )

        assertEquals(DecisionSource.DEFAULT, decision.source)
        assertEquals(ActionDirective.KEEP, decision.action)
        assertEquals(0.2f, decision.confidence, 0.0001f)
        assertEquals(
            "Model confidence is below the safety threshold.",
            decision.fallbackReason
        )
    }

    @Test
    fun remoteModelDecisionIsAccepted() {
        val decision = DecisionMerger().merge(
            notification = testNotification(),
            ruleDecision = RuleDecision.NoMatch,
            modelResult = Result.success(
                AnalysisResult(
                    priority = Priority.HIGH,
                    summary = "Bill due tomorrow",
                    confidence = 0.92f,
                    reason = "Matches billing rule",
                    source = DecisionSource.REMOTE_MODEL
                )
            )
        )

        assertEquals(DecisionSource.REMOTE_MODEL, decision.source)
        assertEquals(Priority.HIGH, decision.priority)
        assertEquals(ActionDirective.RE_NOTIFY, decision.action)
        assertEquals("Bill due tomorrow", decision.summary)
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

    @Test
    fun unclassifiableObservationsFailOpenWithoutCallingModel() {
        val unclassifiableStatuses = listOf(
            ObservationStatus.EMPTY,
            ObservationStatus.REDACTED,
            ObservationStatus.MEDIA_ONLY,
            ObservationStatus.STRUCTURE_ONLY
        )
        unclassifiableStatuses.forEach { status ->
            val decision = DecisionMerger(allowModelAutoDismiss = true).merge(
                notification = testNotification(status = status),
                ruleDecision = RuleDecision.NoMatch,
                modelResult = Result.success(
                    AnalysisResult(
                        priority = Priority.LOW,
                        summary = "Low",
                        confidence = 0.99f,
                        reason = "Model low",
                        source = DecisionSource.LOCAL_MODEL
                    )
                )
            )

            assertEquals("Status $status must fall back to DEFAULT", DecisionSource.DEFAULT, decision.source)
            assertEquals("Status $status must KEEP", ActionDirective.KEEP, decision.action)
            assertNotNull("Status $status must record fallbackReason", decision.fallbackReason)
        }
    }

    @Test
    fun nonCompleteObservationsCanNeverAutoDismiss() {
        val nonCompleteStatuses = ObservationStatus.entries.filter { it != ObservationStatus.COMPLETE }
        nonCompleteStatuses.forEach { status ->
            val hardRuleDecision = DecisionMerger(allowModelAutoDismiss = true).merge(
                notification = testNotification(status = status),
                ruleDecision = RuleDecision.Matched(
                    ruleId = "low",
                    priority = Priority.LOW,
                    reason = "Explicit low"
                ),
                modelResult = null
            )
            assertEquals(
                "Hard rule LOW must not dismiss $status",
                ActionDirective.KEEP,
                hardRuleDecision.action
            )

            val modelDecision = DecisionMerger(allowModelAutoDismiss = true).merge(
                notification = testNotification(status = status),
                ruleDecision = RuleDecision.NoMatch,
                modelResult = Result.success(
                    AnalysisResult(
                        priority = Priority.LOW,
                        summary = "Low",
                        confidence = 0.99f,
                        reason = "Model low",
                        source = DecisionSource.LOCAL_MODEL
                    )
                )
            )
            assertEquals(
                "Model LOW must not dismiss $status",
                ActionDirective.KEEP,
                modelDecision.action
            )
        }
    }
}
