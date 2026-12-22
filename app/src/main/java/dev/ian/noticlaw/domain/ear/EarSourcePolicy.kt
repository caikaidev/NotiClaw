package dev.ian.noticlaw.domain.ear

/**
 * Which apps may reach ear briefing. The monitored-app list exists for the full analysis
 * pipeline (classification, dismissal, forwarding); ear briefing only reads notifications,
 * so it may also cover chat apps the user never added to that list.
 */
enum class EarBriefScope {
    /** Only apps in the monitored list (plus SMS when it is processed). */
    MONITORED_ONLY,

    /** Monitored apps plus well-known chat and SMS apps. */
    MONITORED_AND_CHAT_APPS,

    /** Every app that posts a non-ongoing notification; filters still apply. */
    ALL_APPS
}

object EarSourcePolicy {
    val CHAT_APP_PACKAGES: Set<String> = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.tencent.wework",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "org.telegram.messenger",
        "org.thunderdog.challegram",
        "com.whatsapp",
        "com.android.mms",
        "com.vivo.message",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.messaging"
    )

    /** True when an app outside the monitored list should still be offered to ear briefing. */
    fun shouldBriefUnmonitored(
        scope: EarBriefScope,
        packageName: String,
        isSmsSource: Boolean
    ): Boolean = when (scope) {
        EarBriefScope.MONITORED_ONLY -> false
        EarBriefScope.MONITORED_AND_CHAT_APPS -> isSmsSource || packageName in CHAT_APP_PACKAGES
        EarBriefScope.ALL_APPS -> true
    }
}
