package dev.ian.noticlaw.ui.settings

import dev.ian.noticlaw.forward.BarkConfig
import dev.ian.noticlaw.forward.ForwardConfig
import dev.ian.noticlaw.forward.ForwardTargetType
import dev.ian.noticlaw.forward.TelegramConfig
import dev.ian.noticlaw.forward.WebhookConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ForwardTestActionTest {
    private val bark = BarkConfig("https://api.day.app", "device-key")
    private val unsaved = ForwardConfig(enabled = true, riskAcknowledged = true)

    @Test
    fun filledButUnsavedBarkCanBeTestedBySavingFirst() {
        val draft = unsaved.copy(bark = bark)
        assertEquals(
            ForwardTestAction.SAVE_THEN_TEST,
            forwardTestAction(unsaved, draft, ForwardTargetType.BARK, draftValid = true, testRunning = false)
        )
    }

    @Test
    fun savedBarkTestsImmediately() {
        val saved = unsaved.copy(bark = bark)
        assertEquals(
            ForwardTestAction.TEST,
            forwardTestAction(saved, saved, ForwardTargetType.BARK, draftValid = true, testRunning = false)
        )
    }

    @Test
    fun whitespaceOnlyDifferenceDoesNotRequireSaving() {
        val saved = unsaved.copy(bark = bark)
        val draft = saved.copy(bark = BarkConfig(" https://api.day.app ", "device-key "))
        assertEquals(
            ForwardTestAction.TEST,
            forwardTestAction(saved, draft, ForwardTargetType.BARK, draftValid = true, testRunning = false)
        )
    }

    @Test
    fun editedCredentialsAreSavedBeforeTesting() {
        val saved = unsaved.copy(bark = bark)
        val draft = saved.copy(bark = bark.copy(deviceKey = "new-key"))
        assertEquals(
            ForwardTestAction.SAVE_THEN_TEST,
            forwardTestAction(saved, draft, ForwardTargetType.BARK, draftValid = true, testRunning = false)
        )
    }

    @Test
    fun incompleteInvalidOrBusyDraftCannotBeTested() {
        val missingKey = unsaved.copy(bark = BarkConfig("https://api.day.app", ""))
        assertEquals(
            ForwardTestAction.UNAVAILABLE,
            forwardTestAction(unsaved, missingKey, ForwardTargetType.BARK, draftValid = true, testRunning = false)
        )
        val draft = unsaved.copy(bark = bark)
        assertEquals(
            ForwardTestAction.UNAVAILABLE,
            forwardTestAction(unsaved, draft, ForwardTargetType.BARK, draftValid = false, testRunning = false)
        )
        assertEquals(
            ForwardTestAction.UNAVAILABLE,
            forwardTestAction(draft, draft, ForwardTargetType.BARK, draftValid = true, testRunning = true)
        )
    }

    @Test
    fun webhookAndTelegramFollowTheSameRules() {
        val draft = unsaved.copy(
            webhook = WebhookConfig("https://example.com/hook"),
            telegram = TelegramConfig("123:abc", "42")
        )
        assertEquals(
            ForwardTestAction.SAVE_THEN_TEST,
            forwardTestAction(unsaved, draft, ForwardTargetType.WEBHOOK, draftValid = true, testRunning = false)
        )
        assertEquals(
            ForwardTestAction.SAVE_THEN_TEST,
            forwardTestAction(unsaved, draft, ForwardTargetType.TELEGRAM, draftValid = true, testRunning = false)
        )
        assertEquals(
            ForwardTestAction.TEST,
            forwardTestAction(draft, draft, ForwardTargetType.TELEGRAM, draftValid = true, testRunning = false)
        )
        assertEquals(
            ForwardTestAction.UNAVAILABLE,
            forwardTestAction(
                unsaved,
                unsaved.copy(webhook = WebhookConfig("http://insecure.example")),
                ForwardTargetType.WEBHOOK,
                draftValid = true,
                testRunning = false
            )
        )
    }
}
