package dev.ian.noticlaw.privacy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataEgressPolicyTest {
    private val policy = DataEgressPolicy()

    @Test
    fun networkEgressIsAlwaysDenied() {
        assertFalse(
            policy.isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.NETWORK,
                    containsNotificationContent = true,
                    userInitiated = true
                )
            )
        )
    }

    @Test
    fun networkEgressIsDeniedByDefaultEvenForDevFlagOff() {
        assertFalse(
            DataEgressPolicy(remoteNetworkAllowed = false).isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.NETWORK,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        )
    }

    @Test
    fun networkEgressIsAllowedWhenRemoteAiEnabled() {
        assertTrue(
            DataEgressPolicy(remoteNetworkAllowed = true).isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.NETWORK,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        )
    }

    @Test
    fun localModelIsAllowed() {
        assertTrue(
            policy.isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.LOCAL_MODEL,
                    containsNotificationContent = true,
                    userInitiated = false
                )
            )
        )
    }

    @Test
    fun forwardContentIsDeniedUntilUserOptsIn() {
        val request = DataEgressRequest(
            target = DataEgressTarget.FORWARD,
            containsNotificationContent = true,
            userInitiated = false
        )
        assertFalse(DataEgressPolicy().isAllowed(request))
        assertTrue(DataEgressPolicy(forwardAllowed = true).isAllowed(request))
    }

    @Test
    fun forwardTestPushWithoutContentIsAllowed() {
        assertTrue(
            DataEgressPolicy().isAllowed(
                DataEgressRequest(
                    target = DataEgressTarget.FORWARD,
                    containsNotificationContent = false,
                    userInitiated = true
                )
            )
        )
    }

    @Test
    fun browserShareAndExportedServiceNeverCarryNotificationContent() {
        val restrictedTargets = listOf(
            DataEgressTarget.BROWSER,
            DataEgressTarget.SHARE_INTENT,
            DataEgressTarget.EXPORTED_SERVICE
        )
        restrictedTargets.forEach { target ->
            assertFalse(
                "$target must deny notification content even when user-initiated",
                policy.isAllowed(
                    DataEgressRequest(
                        target = target,
                        containsNotificationContent = true,
                        userInitiated = true
                    )
                )
            )
            assertTrue(
                "$target may open user-initiated non-notification links",
                policy.isAllowed(
                    DataEgressRequest(
                        target = target,
                        containsNotificationContent = false,
                        userInitiated = true
                    )
                )
            )
        }
    }
}
