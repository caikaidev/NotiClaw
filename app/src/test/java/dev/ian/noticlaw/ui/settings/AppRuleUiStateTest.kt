package dev.ian.noticlaw.ui.settings

import dev.ian.noticlaw.data.local.PackageStat
import dev.ian.noticlaw.domain.rules.RuleConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppRuleUiStateTest {

    @Test
    fun mergesLaunchableCapturedAndPreviouslySelectedApps() {
        val states = buildAppRuleStates(
            launchableApps = listOf(
                LaunchableApp("com.example.chat", "Chat"),
                LaunchableApp("com.example.mail", "Mail")
            ),
            capturedPackages = listOf(
                PackageStat("com.example.chat", 4),
                PackageStat("com.example.system", 2)
            ),
            configuration = RuleConfiguration(
                monitoredPackages = setOf("com.example.mail", "com.example.removed"),
                semanticRules = mapOf("com.example.mail" to "Urgent messages")
            )
        )

        assertEquals(
            setOf(
                "com.example.chat",
                "com.example.mail",
                "com.example.system",
                "com.example.removed"
            ),
            states.map(AppRuleUiState::packageName).toSet()
        )

        val chat = states.single { it.packageName == "com.example.chat" }
        assertEquals("Chat", chat.appName)
        assertEquals(4, chat.capturedCount)
        assertFalse(chat.monitored)

        val mail = states.single { it.packageName == "com.example.mail" }
        assertTrue(mail.monitored)
        assertEquals("Urgent messages", mail.semanticRule)

        val removed = states.single { it.packageName == "com.example.removed" }
        assertTrue(removed.monitored)
        assertEquals("com.example.removed", removed.appName)
    }

    @Test
    fun selectedAppsSortBeforeCapturedAndOtherApps() {
        val states = buildAppRuleStates(
            launchableApps = listOf(
                LaunchableApp("com.example.other", "Alpha"),
                LaunchableApp("com.example.selected", "Zulu"),
                LaunchableApp("com.example.captured", "Beta")
            ),
            capturedPackages = listOf(PackageStat("com.example.captured", 1)),
            configuration = RuleConfiguration(
                monitoredPackages = setOf("com.example.selected"),
                semanticRules = emptyMap()
            )
        )

        assertEquals(
            listOf(
                "com.example.selected",
                "com.example.captured",
                "com.example.other"
            ),
            states.map(AppRuleUiState::packageName)
        )
    }
}
