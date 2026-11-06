package dev.ian.noticlaw.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionGuideTest {

    @Test
    fun postNotificationsOnlyAppliesFromAndroid13() {
        assertFalse(PermissionStep.POST_NOTIFICATIONS in PermissionGuide.applicableSteps(32))
        assertTrue(PermissionStep.POST_NOTIFICATIONS in PermissionGuide.applicableSteps(33))
    }

    @Test
    fun detectableStepsIgnoreAcknowledgement() {
        assertFalse(
            PermissionGuide.isSatisfied(
                PermissionStep.BATTERY_OPTIMIZATION,
                granted = emptySet(),
                acknowledged = setOf(PermissionStep.BATTERY_OPTIMIZATION)
            )
        )
    }

    @Test
    fun manualStepsRequireAcknowledgement() {
        assertFalse(
            PermissionGuide.isSatisfied(
                PermissionStep.LOCK_SCREEN,
                granted = setOf(PermissionStep.LOCK_SCREEN),
                acknowledged = emptySet()
            )
        )
        assertTrue(
            PermissionGuide.isSatisfied(
                PermissionStep.LOCK_SCREEN,
                granted = emptySet(),
                acknowledged = setOf(PermissionStep.LOCK_SCREEN)
            )
        )
    }

    @Test
    fun nextPendingSkipsSatisfiedSteps() {
        val steps = PermissionGuide.applicableSteps(34)
        val granted = setOf(PermissionStep.NOTIFICATION_ACCESS, PermissionStep.POST_NOTIFICATIONS)
        assertEquals(
            steps.indexOf(PermissionStep.BATTERY_OPTIMIZATION),
            PermissionGuide.nextPendingIndex(steps, -1, granted, emptySet())
        )
    }

    @Test
    fun nextPendingReturnsSizeWhenEverythingIsSatisfied() {
        val steps = PermissionGuide.applicableSteps(34)
        val granted = steps.filter { it.detectable }.toSet()
        val acknowledged = steps.filterNot { it.detectable }.toSet()
        assertEquals(steps.size, PermissionGuide.nextPendingIndex(steps, -1, granted, acknowledged))
        assertEquals(steps.size, PermissionGuide.satisfiedCount(steps, granted, acknowledged))
    }

    @Test
    fun nextPendingOnlyLooksForward() {
        val steps = PermissionGuide.applicableSteps(34)
        val last = steps.lastIndex
        assertEquals(steps.size, PermissionGuide.nextPendingIndex(steps, last, emptySet(), emptySet()))
    }

    @Test
    fun missingRequiredTracksNotificationAccess() {
        val steps = PermissionGuide.applicableSteps(34)
        assertTrue(PermissionGuide.missingRequired(steps, emptySet(), emptySet()))
        assertFalse(
            PermissionGuide.missingRequired(
                steps,
                setOf(PermissionStep.NOTIFICATION_ACCESS),
                emptySet()
            )
        )
    }
}
