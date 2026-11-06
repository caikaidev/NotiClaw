package dev.ian.noticlaw.forward

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardSenderTest {
    private val server = MockWebServer()
    private val sender = OkHttpForwardSender()

    @After
    fun tearDown() = server.shutdown()

    private fun send(code: Int): ForwardSendResult = runBlocking {
        server.enqueue(MockResponse().setResponseCode(code))
        sender.send(ForwardHttpRequest(server.url("/hook").toString(), "{}"))
    }

    @Test
    fun postsJsonBody() {
        assertEquals(ForwardSendResult.Success, send(200))
        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("{}", recorded.body.readUtf8())
        assertTrue(recorded.getHeader("Content-Type")!!.startsWith("application/json"))
    }

    @Test
    fun serverErrorsAndRateLimitsRetry() {
        assertTrue(send(500) is ForwardSendResult.Retryable)
        assertTrue(send(429) is ForwardSendResult.Retryable)
    }

    @Test
    fun clientErrorsAreFinal() {
        assertTrue(send(401) is ForwardSendResult.Permanent)
        assertTrue(send(302) is ForwardSendResult.Permanent)
    }

    @Test
    fun invalidUrlIsFinal() = runBlocking {
        assertTrue(sender.send(ForwardHttpRequest("not a url", "{}")) is ForwardSendResult.Permanent)
    }
}
