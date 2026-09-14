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
