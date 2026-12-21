package dev.ian.noticlaw.ui.settings

import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardTargetType

/** What the per-target "Test" button does for the current draft. */
internal enum class ForwardTestAction {
    /** Credentials missing or invalid, or a test is already running. */
    UNAVAILABLE,

    /** The saved credentials match the draft; test right away. */
    TEST,

    /** The draft has unsaved credentials; save the form, then test. */
    SAVE_THEN_TEST
}

internal fun forwardTestAction(
    saved: ForwardConfig,
    draft: ForwardConfig,
    type: ForwardTargetType,
    draftValid: Boolean,
    testRunning: Boolean
): ForwardTestAction {
    if (testRunning || !draft.isConfigured(type)) return ForwardTestAction.UNAVAILABLE
    if (saved.isConfigured(type) && saved.credentialsFor(type) == draft.credentialsFor(type)) {
        return ForwardTestAction.TEST
    }
    return if (draftValid) ForwardTestAction.SAVE_THEN_TEST else ForwardTestAction.UNAVAILABLE
}

private fun ForwardConfig.credentialsFor(type: ForwardTargetType): Any = when (type) {
    ForwardTargetType.BARK -> bark.copy(serverUrl = bark.serverUrl.trim(), deviceKey = bark.deviceKey.trim())
    ForwardTargetType.WEBHOOK -> webhook.copy(url = webhook.url.trim())
    ForwardTargetType.TELEGRAM -> telegram.copy(botToken = telegram.botToken.trim(), chatId = telegram.chatId.trim())
}
