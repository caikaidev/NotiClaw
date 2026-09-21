package dev.ian.noticlaw.ai.remote

import dev.ian.noticlaw.domain.analyzer.DecisionSource
import dev.ian.noticlaw.domain.analyzer.Priority
import dev.ian.noticlaw.domain.rules.AnalysisRules
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.testNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RemoteChatAnalyzerTest {
    private val rules = AnalysisRules(
        analysisEnabled = true,
        semanticRules = listOf("Bills are HIGH")
    )

    @Test
    fun successfulResponseIsParsedAsRemoteModelDecision() = runTest {
        val transport = FakeTransport(
            "PRIORITY: HIGH\nSUMMARY: Bill due\nCONFIDENCE: 0.9\nREASON: Matches billing rule"
        )
        val analyzer = RemoteChatAnalyzer(
            remoteConfig = MutableStateFlow(usableConfig()),
            transport = transport,
            egressPolicy = DataEgressPolicy(remoteNetworkAllowed = true)
        )

        val result = analyzer.analyze(testNotification(), rules)

        assertEquals(DecisionSource.REMOTE_MODEL, result.source)
        assertEquals(Priority.HIGH, result.priority)
        assertEquals(0.9f, result.confidence, 0.0001f)
        assertEquals("Bill due", result.summary)
        val request = transport.lastRequest!!
        assertEquals("https://example.test/v1/chat/completions", request.endpoint)
        assertEquals("test-key", request.apiKey)
        assertEquals("test-model", request.model)
        assertTrue(request.prompt.contains("Bills are HIGH"))
    }

    @Test
    fun fullEndpointUrlIsNotSuffixedAgain() {
        val config = RemoteAiConfig(
            enabled = true,
            baseUrl = "https://example.test/v1/chat/completions",
            apiKey = "k",
            model = "m"
        )
        assertEquals(
            "https://example.test/v1/chat/completions",
            config.chatCompletionsUrl
        )
    }

    @Test
    fun baseUrlTrailingSlashIsNormalized() {
        val config = RemoteAiConfig(
            enabled = true,
            baseUrl = "https://example.test/v1/",
            apiKey = "k",
            model = "m"
        )
        assertEquals(
            "https://example.test/v1/chat/completions",
            config.chatCompletionsUrl
        )
    }

    @Test
    fun unusableConfigFailsBeforeAnyNetworkCall() = runTest {
        val transport = FakeTransport("should not be used")
        val analyzer = RemoteChatAnalyzer(
            remoteConfig = MutableStateFlow(RemoteAiConfig(enabled = false)),
            transport = transport,
            egressPolicy = DataEgressPolicy(remoteNetworkAllowed = true)
        )

        try {
            analyzer.analyze(testNotification(), rules)
            fail("Expected an exception for an unusable config")
        } catch (expected: IllegalStateException) {
            // expected
        }
        assertEquals(null, transport.lastRequest)
    }

    @Test
    fun egressPolicyDenialBlocksNetworkCall() = runTest {
        val transport = FakeTransport("should not be used")
        val analyzer = RemoteChatAnalyzer(
            remoteConfig = MutableStateFlow(usableConfig()),
            transport = transport,
            egressPolicy = DataEgressPolicy(remoteNetworkAllowed = false)
        )

        try {
            analyzer.analyze(testNotification(), rules)
            fail("Expected an exception when egress is denied")
        } catch (expected: IllegalStateException) {
            // expected
        }
        assertEquals(null, transport.lastRequest)
    }

    private fun usableConfig() = RemoteAiConfig(
        enabled = true,
        baseUrl = "https://example.test/v1",
        apiKey = "test-key",
        model = "test-model"
    )

    private class FakeTransport(
        private val response: String
    ) : ChatCompletionTransport {
        var lastRequest: ChatCompletionRequest? = null

        override suspend fun complete(request: ChatCompletionRequest): String {
            lastRequest = request
            return response
        }
    }
}
