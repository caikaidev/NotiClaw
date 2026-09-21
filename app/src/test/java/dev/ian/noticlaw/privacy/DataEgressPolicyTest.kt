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
}
