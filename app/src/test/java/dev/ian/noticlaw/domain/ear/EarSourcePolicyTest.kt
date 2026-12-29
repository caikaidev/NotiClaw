package dev.ian.noticlaw.domain.ear

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarSourcePolicyTest {

    @Test
    fun defaultScopeCoversWeChatAndSmsButNotArbitraryApps() {
        val scope = EarBriefingConfig().briefScope
        assertTrue(EarSourcePolicy.shouldBriefUnmonitored(scope, "com.tencent.mm", isSmsSource = false))
        assertTrue(EarSourcePolicy.shouldBriefUnmonitored(scope, "com.example.sms", isSmsSource = true))
        assertFalse(EarSourcePolicy.shouldBriefUnmonitored(scope, "com.example.shop", isSmsSource = false))
    }

    @Test
    fun monitoredOnlyNeverAddsAppsAndAllAppsAddsEverything() {
        assertFalse(
            EarSourcePolicy.shouldBriefUnmonitored(EarBriefScope.MONITORED_ONLY, "com.tencent.mm", isSmsSource = true)
        )
        assertTrue(
            EarSourcePolicy.shouldBriefUnmonitored(EarBriefScope.ALL_APPS, "com.example.shop", isSmsSource = false)
        )
    }
}
