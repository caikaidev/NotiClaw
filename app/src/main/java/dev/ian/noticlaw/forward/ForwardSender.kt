package dev.ian.noticlaw.forward

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed interface ForwardSendResult {
    data object Success : ForwardSendResult
    data class Retryable(val reason: String) : ForwardSendResult
    data class Permanent(val reason: String) : ForwardSendResult
}

interface ForwardSender {
    suspend fun send(request: ForwardHttpRequest): ForwardSendResult
}

class OkHttpForwardSender(
    private val client: OkHttpClient = defaultClient()
) : ForwardSender {

    override suspend fun send(request: ForwardHttpRequest): ForwardSendResult =
        withContext(Dispatchers.IO) {
            val httpRequest = try {
                Request.Builder()
                    .url(request.url)
                    .post(request.body.toRequestBody(request.contentType.toMediaType()))
                    .build()
            } catch (invalid: IllegalArgumentException) {
                return@withContext ForwardSendResult.Permanent("invalid URL")
            }
            try {
                client.newCall(httpRequest).execute().use { response ->
                    classifyStatus(response.code)
                }
            } catch (failure: IOException) {
                // Exception messages can embed the URL; report only the type.
                ForwardSendResult.Retryable(failure.javaClass.simpleName)
            }
        }

    companion object {
        private const val TIMEOUT_SECONDS = 15L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        internal fun classifyStatus(code: Int): ForwardSendResult = when {
            code in 200..299 -> ForwardSendResult.Success
            code == 408 || code == 429 || code >= 500 -> ForwardSendResult.Retryable("HTTP $code")
            else -> ForwardSendResult.Permanent("HTTP $code")
        }
    }
}
