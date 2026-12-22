package dev.ian.noticlaw.ai.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class CloudflareRelayRequest(
    val endpoint: String,
    val relayToken: String,
    val model: String,
    val prompt: String,
    val maxTokens: Int = DEFAULT_MAX_TOKENS
) {
    override fun toString(): String =
        "CloudflareRelayRequest(endpoint=$endpoint, model=$model, promptChars=${prompt.length}, maxTokens=$maxTokens)"

    companion object {
        const val DEFAULT_MAX_TOKENS = 128
    }
}

class CloudflareRelayException(
    val httpStatusCode: Int?,
    message: String
) : IOException(message)

interface CloudflareRelayTransport {
    suspend fun generate(request: CloudflareRelayRequest): String
}

/**
 * OkHttp client for the Cloudflare Workers AI relay (`POST /generate`) following
 * QuillKey's contract:
 * - Header: `x-relay-token: <token>`
 * - Body: `{"prompt": "...", "model": "@cf/zai-org/glm-4.7-flash", "maxTokens": 128}`
 * - Response: `{"text": "..."}`
 *
 * Redirects are disabled to prevent token leakage across redirect targets, and raw
 * prompts/tokens are never logged.
 */
class HttpCloudflareRelayTransport(
    private val client: OkHttpClient = defaultClient()
) : CloudflareRelayTransport {

    override suspend fun generate(request: CloudflareRelayRequest): String =
        withContext(Dispatchers.IO) {
            if (!CloudflareRelayConfig.isAllowedRelayEndpoint(request.endpoint)) {
                throw CloudflareRelayException(
                    httpStatusCode = null,
                    message = "Cloudflare relay endpoint must use HTTPS."
                )
            }
            val token = request.relayToken.trim()
            if (token.isEmpty()) {
                throw CloudflareRelayException(
                    httpStatusCode = null,
                    message = "Cloudflare relay token is missing."
                )
            }

            val payload = JSONObject()
                .put("prompt", request.prompt)
                .put("model", request.model)
                .put("maxTokens", request.maxTokens)
                .toString()

            val httpRequest = Request.Builder()
                .url(request.endpoint)
                .header("Content-Type", "application/json")
                .header(HEADER_RELAY_TOKEN, token)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            client.newCall(httpRequest).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw CloudflareRelayException(
                        httpStatusCode = response.code,
                        message = "Cloudflare relay failed with HTTP ${response.code}"
                    )
                }
                extractText(body)
            }
        }

    private fun extractText(body: String): String {
        val json = runCatching { JSONObject(body) }.getOrElse {
            throw CloudflareRelayException(
                httpStatusCode = null,
                message = "Cloudflare relay returned invalid JSON."
            )
        }
        val direct = json.optString("text", "").trim()
        if (direct.isNotEmpty()) return direct

        val alt = json.optString("response", "").trim()
        if (alt.isNotEmpty()) return alt

        val choices = json.optJSONArray("choices")
        val openAiText = choices?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            ?.trim()
            .orEmpty()
        if (openAiText.isNotEmpty()) return openAiText

        throw CloudflareRelayException(
            httpStatusCode = null,
            message = "Cloudflare relay returned empty text."
        )
    }

    companion object {
        const val HEADER_RELAY_TOKEN = "x-relay-token"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 2_000L
        const val DEFAULT_READ_TIMEOUT_MS = 3_000L
        const val DEFAULT_CALL_TIMEOUT_MS = 3_500L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(DEFAULT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }
}
