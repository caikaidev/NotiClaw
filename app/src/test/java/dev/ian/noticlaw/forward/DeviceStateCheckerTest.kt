package dev.ian.noticlaw.forward

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceStateCheckerTest {
    private var now = 10_000_000L
    private val source = FakeDeviceStateSource()
    private val checker = DeviceStateChecker(source) { now }

    @Test
    fun unlockedAndInteractiveIsNotLockedOrOff() {
        assertFalse(DeviceStateChecker(FakeDeviceStateSource(false, true)).isLockedOrScreenOff())
    }

    @Test
    fun lockedCounts() {
        assertTrue(DeviceStateChecker(FakeDeviceStateSource(true, true)).isLockedOrScreenOff())
    }

    @Test
    fun screenOffCounts() {
        assertTrue(DeviceStateChecker(FakeDeviceStateSource(false, false)).isLockedOrScreenOff())
    }

    @Test
    fun minimumAwayTimeIsMeasuredFromAwaySince() {
        source.locked = true
        source.awaySince = now - 4 * 60_000L
        assertTrue(checker.isAway())
        assertFalse(checker.isAway(minAwayMillis = 5 * 60_000L))
        now += 60_000L
        assertTrue(checker.isAway(minAwayMillis = 5 * 60_000L))
    }

    @Test
    fun unknownAwayStartNeverSatisfiesAMinimum() {
        source.locked = true
        assertFalse(checker.isAway(minAwayMillis = 60_000L))
    }

    @Test
    fun inUseIsNeverAway() {
        source.awaySince = now - 60 * 60_000L
        assertFalse(checker.isAway(minAwayMillis = 60_000L))
    }

    @Test
    fun unlockAfterPostingCountsAsEngagement() {
        assertFalse(checker.userEngagedSince(postedAt = 5_000L, notificationKey = "k"))
        source.lastUnlockAt = 4_000L
        assertFalse(checker.userEngagedSince(postedAt = 5_000L, notificationKey = "k"))
        source.lastUnlockAt = 6_000L
        assertTrue(checker.userEngagedSince(postedAt = 5_000L, notificationKey = "k"))
    }

    @Test
    fun unlockWithinConfirmWindowMeansInUse() {
        val postedAt = now
        source.locked = true
        now += 6_000L
        source.locked = false
        source.lastUnlockAt = now
        now += 4_000L
        assertTrue(checker.userEngagedSince(postedAt = postedAt, notificationKey = "k"))
        assertFalse(checker.isAway())
    }

    @Test
    fun handledNotificationCountsAsEngagement() {
        source.handledKeys += "k"
        assertTrue(checker.userEngagedSince(postedAt = 5_000L, notificationKey = "k"))
        assertFalse(checker.userEngagedSince(postedAt = 5_000L, notificationKey = "other"))
        assertFalse(checker.userEngagedSince(postedAt = 5_000L, notificationKey = null))
    }
}

class DeviceActivityTrackerTest {
    private var now = 1_000L
    private val tracker = DeviceActivityTracker { now }

    @Test
    fun screenOffStartsAbsenceAndUnlockEndsIt() {
        tracker.onScreenOff()
        assertEquals(1_000L, tracker.awaySinceMillis)
        now = 5_000L
        tracker.onUserPresent()
        assertNull(tracker.awaySinceMillis)
        assertEquals(5_000L, tracker.lastUnlockAtMillis)
    }

    @Test
    fun wakingOntoLockScreenKeepsAbsence() {
        tracker.onScreenOff()
        now = 9_000L
        tracker.onScreenOn(keyguardLocked = true)
        tracker.onScreenOff()
        assertEquals(1_000L, tracker.awaySinceMillis)
    }

    @Test
    fun screenOnWithoutKeyguardEndsAbsence() {
        tracker.onScreenOff()
        tracker.onScreenOn(keyguardLocked = false)
        assertNull(tracker.awaySinceMillis)
    }

    @Test
    fun handledKeysAreRemembered() {
        assertFalse(tracker.wasHandled("a"))
        tracker.markHandled("a")
        assertTrue(tracker.wasHandled("a"))
    }
}
