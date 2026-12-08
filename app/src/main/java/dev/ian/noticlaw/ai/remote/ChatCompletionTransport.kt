package dev.ian.noticlaw.ai.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ChatCompletionRequest(
    val endpoint: String,
    val apiKey: String,
    val model: String,
    val prompt: String,
    val maxOutputTokens: Int
) {
    override fun toString(): String =
        "ChatCompletionRequest(endpoint=$endpoint, model=$model, promptChars=${prompt.length}, maxOutputTokens=$maxOutputTokens)"
}

class RemoteAiException(
    val httpStatusCode: Int?,
    message: String
) : IOException(message)

/**
 * Abstraction over the wire call so analyzers stay unit-testable without a network.
 */
interface ChatCompletionTransport {
    suspend fun complete(request: ChatCompletionRequest): String
}

/**
 * Minimal OpenAI-compatible chat completions client built on HttpURLConnection so
 * the dev build needs no extra dependencies. Never logs or exposes the API key.
 */
class HttpChatCompletionTransport(
    private val connectTimeoutMillis: Int = DEFAULT_CONNECT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_READ_TIMEOUT_MILLIS
) : ChatCompletionTransport {
    override suspend fun complete(request: ChatCompletionRequest): String =
        withContext(Dispatchers.IO) {
            val payload = JSONObject()
                .put("model", request.model)
                .put("temperature", 0)
                .put("max_tokens", request.maxOutputTokens)
                .put(
                    "messages",
                    org.json.JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", request.prompt)
                    )
                )
                .toString()

            val connection = (URL(request.endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMillis
                readTimeout = readTimeoutMillis
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer ${request.apiKey}")
            }
            try {
                connection.outputStream.use { output ->
                    output.write(payload.toByteArray(Charsets.UTF_8))
                }
                val status = connection.responseCode
                val body = (
                    if (status in 200..299) {
                        connection.inputStream
                    } else {
                        connection.errorStream
                    }
                    )?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    throw RemoteAiException(
                        httpStatusCode = status,
                        message = "Remote model request failed with HTTP $status: " +
                            body.take(MAX_ERROR_BODY_CHARS)
                    )
                }
                extractContent(body)
            } finally {
                connection.disconnect()
            }
        }

    private fun extractContent(body: String): String {
        val choices = JSONObject(body).optJSONArray("choices")
            ?: throw RemoteAiException(
                httpStatusCode = null,
                message = "Remote model response had no choices."
            )
        if (choices.length() == 0) {
            throw RemoteAiException(
                httpStatusCode = null,
                message = "Remote model response had no choices."
            )
        }
        val content = choices.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
        if (content.isBlank()) {
            throw RemoteAiException(
                httpStatusCode = null,
                message = "Remote model returned an empty message."
            )
        }
        return content
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MILLIS = 10_000
        const val DEFAULT_READ_TIMEOUT_MILLIS = 25_000
        private const val MAX_ERROR_BODY_CHARS = 200
    }
}
