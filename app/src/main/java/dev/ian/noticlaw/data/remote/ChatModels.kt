package dev.ian.noticlaw.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// ── Request ──────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    @Json(name = "response_format") val responseFormat: ResponseFormat? = null,
    val temperature: Double? = null
)

@JsonClass(generateAdapter = true)
data class ChatMessage(
    val role: String,   // "system" | "user" | "assistant"
    val content: String
)

@JsonClass(generateAdapter = true)
data class ResponseFormat(
    val type: String   // "json_object" | "text"
)

// ── Response ─────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ChatResponse(
    val id: String? = null,
    val model: String? = null,
    val choices: List<ChatChoice> = emptyList(),
    val usage: Usage? = null
)

@JsonClass(generateAdapter = true)
data class ChatChoice(
    val index: Int = 0,
    val message: ChatMessage? = null,
    @Json(name = "finish_reason") val finishReason: String? = null
)

@JsonClass(generateAdapter = true)
data class Usage(
    @Json(name = "prompt_tokens") val promptTokens: Int = 0,
    @Json(name = "completion_tokens") val completionTokens: Int = 0,
    @Json(name = "total_tokens") val totalTokens: Int = 0
)
