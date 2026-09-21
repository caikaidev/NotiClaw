package dev.ian.noticlaw.ai.remote

import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.domain.analyzer.AnalysisResult
import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.NotificationAnalyzer
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RoutingAnalyzerTest {
    private val rules = AnalysisRules(analysisEnabled = true, semanticRules = listOf("rule"))

    @Test
    fun remoteIsUsedWhenBuildAllowsAndConfigUsable() = runTest {
        assumeTrue(
            "Remote routing only exists in REMOTE_AI_ENABLED builds",
            BuildConfig.REMOTE_AI_ENABLED
        )
        val remote = StubAnalyzer(DecisionSource.REMOTE_MODEL)
        val local = StubAnalyzer(DecisionSource.LOCAL_MODEL)
        val routing = RoutingAnalyzer(
            remoteConfig = MutableStateFlow(usableConfig()),
            remoteAnalyzer = remote,
            localAnalyzer = local
        )

        val result = routing.analyze(testNotification(), rules)

        assertEquals(DecisionSource.REMOTE_MODEL, result.source)
        assertEquals(1, remote.calls)
        assertEquals(0, local.calls)
        assertTrue(routing.isRemoteActive)
    }

    @Test
    fun localIsUsedWhenRemoteDisabledOrIncomplete() = runTest {
        val remote = StubAnalyzer(DecisionSource.REMOTE_MODEL)
        val local = StubAnalyzer(DecisionSource.LOCAL_MODEL)
        val routing = RoutingAnalyzer(
            remoteConfig = MutableStateFlow(
                usableConfig().copy(enabled = false)
            ),
            remoteAnalyzer = remote,
            localAnalyzer = local
        )

        val result = routing.analyze(testNotification(), rules)

        assertEquals(DecisionSource.LOCAL_MODEL, result.source)
        assertEquals(0, remote.calls)
        assertEquals(1, local.calls)
        assertFalse(routing.isRemoteActive)
    }

    @Test
    fun remoteNeverActiveWhenBuildDisallowsIt() {
        assumeTrue(
            "This check only applies to builds without REMOTE_AI_ENABLED",
            !BuildConfig.REMOTE_AI_ENABLED
        )
        assertFalse(RoutingAnalyzer.isRemoteActive(usableConfig()))
    }

    private fun usableConfig() = RemoteAiConfig(
        enabled = true,
        baseUrl = "https://example.test/v1",
        apiKey = "test-key",
        model = "test-model"
    )

    private class StubAnalyzer(
        private val source: DecisionSource
    ) : NotificationAnalyzer {
        var calls = 0

        override suspend fun analyze(
            notification: NormalizedNotification,
            rules: AnalysisRules
        ): AnalysisResult {
            calls++
            return AnalysisResult(
                priority = Priority.NORMAL,
                summary = null,
                confidence = 0.9f,
                reason = "stub",
                source = source
            )
        }
    }
}
