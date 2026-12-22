package dev.ian.noticlaw.ai.remote

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareRelayClientTest {

    @Test
    fun sendsQuillKeyContractHeadersAndBodyAndParsesTextResponse() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"text":"SENTENCE: Your package is ready to pick up.\nPHRASES: ready to | pick up"}""")
        )
        server.start()
        try {
            val transport = HttpCloudflareRelayTransport()
            val endpoint = server.url("/generate").toString()
            val reply = transport.generate(
                CloudflareRelayRequest(
                    endpoint = endpoint,
                    relayToken = "relay-secret-token",
                    model = CloudflareRelayConfig.DEFAULT_MODEL,
                    prompt = "Rewrite this message.",
                    maxTokens = 128
                )
            )
            assertTrue(reply.contains("Your package is ready to pick up."))

            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("relay-secret-token", recorded.getHeader("x-relay-token"))
            assertTrue(recorded.getHeader("Content-Type").orEmpty().startsWith("application/json"))
            val body = JSONObject(recorded.body.readUtf8())
            assertEquals("Rewrite this message.", body.getString("prompt"))
            assertEquals("@cf/zai-org/glm-4.7-flash", body.getString("model"))
            assertEquals(128, body.getInt("maxTokens"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsNonHttpsRemoteUrlsAndDisablesRedirects() = runTest {
        assertTrue(CloudflareRelayConfig.isAllowedRelayEndpoint("https://gemini.kaiye.im/generate"))
        assertFalse(CloudflareRelayConfig.isAllowedRelayEndpoint("http://gemini.kaiye.im/generate"))

        val client = HttpCloudflareRelayTransport.defaultClient()
        assertFalse("Redirects must be disabled", client.followRedirects)
        assertFalse("SSL redirects must be disabled", client.followSslRedirects)
    }
}
