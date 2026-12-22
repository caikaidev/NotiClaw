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

    override fun buildRequest(message: ForwardMessage): ForwardHttpRequest {
        val json = JSONObject()
            .put("device_key", deviceKey)
            .put("title", message.forwardHeading())
            .put("body", message.bodyWithNotices())
            .put("group", if (message.charge != null) CHARGE_GROUP else DEFAULT_GROUP)
        if (message.charge != null) {
            // Breaks through Focus / Do Not Disturb on iOS so a charge is seen at once.
            json.put("level", "timeSensitive")
        }
        return ForwardHttpRequest(
            url = serverUrl.trim().trimEnd('/') + "/push",
            body = json.toString()
        )
    }

    private companion object {
        const val DEFAULT_GROUP = "NotiClaw"
        const val CHARGE_GROUP = "NotiClaw-扣费"
    }
}

class WebhookTarget(private val url: String) : ForwardTarget {
    override val type = ForwardTargetType.WEBHOOK

    override fun buildRequest(message: ForwardMessage): ForwardHttpRequest {
        val charge = message.charge?.let { alert ->
            JSONObject()
                .put("kind", alert.kind.name)
                .put("amount", alert.amount ?: JSONObject.NULL)
                .put("currency", "CNY")
                .put("merchant", alert.merchant ?: JSONObject.NULL)
                .put("headline", alert.headline())
        }
        return ForwardHttpRequest(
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
                .put("priority", if (message.charge != null) "high" else "normal")
                .put("charge", charge ?: JSONObject.NULL)
                .put("verification_code", message.isVerificationCode)
                .put(
                    "safety_notice",
                    if (message.isVerificationCode) VERIFICATION_CODE_SAFETY_NOTICE else JSONObject.NULL
                )
                .toString()
        )
    }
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
                .put("text", message.forwardHeading() + "\n" + message.bodyWithNotices())
                .toString()
        )
}
