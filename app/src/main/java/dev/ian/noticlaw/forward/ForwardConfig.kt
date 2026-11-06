package dev.ian.noticlaw.forward

data class BarkConfig(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val deviceKey: String = ""
) {
    val isConfigured: Boolean get() = serverUrl.isNotBlank() && deviceKey.isNotBlank()

    companion object {
        const val DEFAULT_SERVER_URL = "https://api.day.app"
    }
}

data class WebhookConfig(val url: String = "") {
    val isConfigured: Boolean get() = url.isNotBlank()
}

data class TelegramConfig(
    val botToken: String = "",
    val chatId: String = ""
) {
    val isConfigured: Boolean get() = botToken.isNotBlank() && chatId.isNotBlank()
}

data class ForwardConfig(
    val enabled: Boolean = false,
    /** Set once the user has confirmed the first-time risk disclosure. */
    val riskAcknowledged: Boolean = false,
    val rule: ForwardRule = ForwardRule(),
    val bark: BarkConfig = BarkConfig(),
    val webhook: WebhookConfig = WebhookConfig(),
    val telegram: TelegramConfig = TelegramConfig()
) {
    /** Content may leave the device only after the master switch and the disclosure. */
    val egressAllowed: Boolean get() = enabled && riskAcknowledged

    fun isConfigured(type: ForwardTargetType): Boolean = when (type) {
        ForwardTargetType.BARK -> bark.isConfigured
        ForwardTargetType.WEBHOOK -> webhook.isConfigured
        ForwardTargetType.TELEGRAM -> telegram.isConfigured
    }

    fun targetFor(type: ForwardTargetType): ForwardTarget? {
        if (!isConfigured(type)) return null
        return when (type) {
            ForwardTargetType.BARK -> BarkTarget(bark.serverUrl, bark.deviceKey)
            ForwardTargetType.WEBHOOK -> WebhookTarget(webhook.url)
            ForwardTargetType.TELEGRAM -> TelegramTarget(telegram.botToken, telegram.chatId)
        }
    }
}

/** Webhook and Bark servers must use HTTPS so message text is never sent in clear. */
fun isHttpsUrl(url: String): Boolean = url.trim().startsWith("https://", ignoreCase = true) &&
    url.trim().length > "https://".length
