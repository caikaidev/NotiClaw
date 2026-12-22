package dev.ian.noticlaw.forward

import dev.ian.noticlaw.domain.message.ChargeRules

data class BarkConfig(
    val serverUrl: String = DEFAULT_SERVER_URL,
    val deviceKey: String = ""
) {
    val isConfigured: Boolean get() = isHttpsUrl(serverUrl) && deviceKey.isNotBlank()

    override fun toString(): String =
        "BarkConfig(serverUrl=$serverUrl, deviceKeyConfigured=${deviceKey.isNotBlank()})"

    companion object {
        const val DEFAULT_SERVER_URL = "https://api.day.app"
    }
}

data class WebhookConfig(val url: String = "") {
    val isConfigured: Boolean get() = isHttpsUrl(url)

    override fun toString(): String = "WebhookConfig(configured=$isConfigured)"
}

data class TelegramConfig(
    val botToken: String = "",
    val chatId: String = ""
) {
    val isConfigured: Boolean get() = botToken.isNotBlank() && chatId.isNotBlank()

    override fun toString(): String =
        "TelegramConfig(botTokenConfigured=${botToken.isNotBlank()}, chatIdConfigured=${chatId.isNotBlank()})"
}

data class ForwardConfig(
    val enabled: Boolean = false,
    /** Set once the user has confirmed the first-time risk disclosure. */
    val riskAcknowledged: Boolean = false,
    val rule: ForwardRule = ForwardRule(),
    val bark: BarkConfig = BarkConfig(),
    val webhook: WebhookConfig = WebhookConfig(),
    val telegram: TelegramConfig = TelegramConfig(),
    /** Charge-notice detection; also drives the on-device alert when forwarding is off. */
    val charge: ChargeRules = ChargeRules(),
    /**
     * Forward SMS as a source of its own, independent of the monitored apps and of
     * [ForwardRule.packages]. On by default so it follows the master switch.
     */
    val smsEnabled: Boolean = true
) {
    /** Content may leave the device only after the master switch and the disclosure. */
    val egressAllowed: Boolean get() = enabled && riskAcknowledged

    val smsForwardAllowed: Boolean get() = egressAllowed && smsEnabled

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
