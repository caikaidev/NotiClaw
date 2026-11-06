package dev.ian.noticlaw.forward

import org.json.JSONObject

data class ForwardHttpRequest(
    val url: String,
    val body: String,
    val contentType: String = JSON_CONTENT_TYPE
) {
    // The URL embeds secrets (Telegram token, webhook path), so it stays out of logs.
    override fun toString(): String = "ForwardHttpRequest(bodyChars=${body.length})"

    companion object {
        const val JSON_CONTENT_TYPE = "application/json; charset=utf-8"
    }
}

interface ForwardTarget {
    val type: ForwardTargetType
    fun buildRequest(message: ForwardMessage): ForwardHttpRequest
}

class BarkTarget(
    private val serverUrl: String,
    private val deviceKey: String
) : ForwardTarget {
    override val type = ForwardTargetType.BARK

    override fun buildRequest(message: ForwardMessage): ForwardHttpRequest =
        ForwardHttpRequest(
            url = serverUrl.trim().trimEnd('/') + "/push",
            body = JSONObject()
                .put("device_key", deviceKey)
                .put("title", message.heading())
                .put("body", message.body)
                .put("group", "NotiClaw")
                .toString()
        )
}

class WebhookTarget(private val url: String) : ForwardTarget {
    override val type = ForwardTargetType.WEBHOOK

    override fun buildRequest(message: ForwardMessage): ForwardHttpRequest =
        ForwardHttpRequest(
            url = url.trim(),
            body = JSONObject()
                .put("title", message.title ?: JSONObject.NULL)
                .put("body", message.body)
                .put("sender", message.sender ?: JSONObject.NULL)
                .put("package", message.packageName)
                .put("app", message.appName ?: JSONObject.NULL)
                .put("timestamp", message.timestamp)
                .put("sim_slot", message.simSlot ?: JSONObject.NULL)
                .put("source", message.source.name)
                .toString()
        )
}

class TelegramTarget(
    private val botToken: String,
    private val chatId: String
) : ForwardTarget {
    override val type = ForwardTargetType.TELEGRAM

    override fun buildRequest(message: ForwardMessage): ForwardHttpRequest =
        ForwardHttpRequest(
            url = "https://api.telegram.org/bot${botToken.trim()}/sendMessage",
            body = JSONObject()
                .put("chat_id", chatId.trim())
                .put("text", message.heading() + "\n" + message.body)
                .toString()
        )
}
