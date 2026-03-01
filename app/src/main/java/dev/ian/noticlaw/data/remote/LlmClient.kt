package dev.ian.noticlaw.data.remote

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

/**
 * LLM client that dynamically builds a Retrofit instance based on user-configured
 * Base URL and API Key. Supports any OpenAI-compatible endpoint.
 */
class LlmClient {

    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(
            HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BODY
            }
        )
        .build()

    private var cachedBaseUrl: String? = null
    private var cachedService: LlmApiService? = null

    private fun getService(baseUrl: String): LlmApiService {
        val normalizedUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"
        if (normalizedUrl == cachedBaseUrl && cachedService != null) {
            return cachedService!!
        }
        val retrofit = Retrofit.Builder()
            .baseUrl(normalizedUrl)
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
        cachedService = retrofit.create(LlmApiService::class.java)
        cachedBaseUrl = normalizedUrl
        return cachedService!!
    }

    /**
     * Send a chat completion request to the configured LLM endpoint.
     */
    suspend fun chat(
        baseUrl: String,
        apiKey: String,
        messages: List<ChatMessage>,
        model: String,
        jsonMode: Boolean = false
    ): Result<ChatResponse> = runCatching {
        val service = getService(baseUrl)
        val request = ChatRequest(
            model = model,
            messages = messages,
            responseFormat = if (jsonMode) ResponseFormat(type = "json_object") else null
        )
        service.chatCompletion(
            authHeader = "Bearer $apiKey",
            request = request
        )
    }

    /**
     * Lightweight connectivity test: send a simple prompt and verify we get a response.
     */
    suspend fun testConnection(
        baseUrl: String,
        apiKey: String,
        model: String
    ): Result<String> = runCatching {
        val response = chat(
            baseUrl = baseUrl,
            apiKey = apiKey,
            messages = listOf(ChatMessage(role = "user", content = "Hi, reply with 'ok'.")),
            model = model,
            jsonMode = false
        ).getOrThrow()
        response.choices.firstOrNull()?.message?.content ?: "No response"
    }

    companion object {
        @Volatile
        private var INSTANCE: LlmClient? = null

        fun getInstance(): LlmClient {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LlmClient().also { INSTANCE = it }
            }
        }
    }
}
