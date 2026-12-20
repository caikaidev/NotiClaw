package dev.ian.noticlaw.ui.navigation

/**
 * Screen route constants for the NotiClaw app navigation graph.
 */
object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val SETTINGS_PAGE_ARG = "page"
    const val SETTINGS_ROUTE = "$SETTINGS?$SETTINGS_PAGE_ARG={$SETTINGS_PAGE_ARG}"
    const val AUDIT_LOG = "audit_log"
    const val CORPUS = "corpus"
    const val ONBOARDING = "onboarding"
    const val STATUS = "status"
    const val MESSAGE_SAMPLES = "message_samples"

    fun settings(page: String? = null): String =
        if (page == null) SETTINGS else "$SETTINGS?$SETTINGS_PAGE_ARG=$page"
}
