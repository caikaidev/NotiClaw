package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.ConnectedHeadphone
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import dev.ian.noticlaw.ear.EarNotificationStatus.BLUETOOTH_UNTRUSTED
import dev.ian.noticlaw.ear.EarNotificationStatus.READY
import dev.ian.noticlaw.ear.EarNotificationStatus.SPEAKING
import dev.ian.noticlaw.ear.EarNotificationStatus.STANDBY
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EarNotificationStatusTest {
    private val buds = ConnectedHeadphone("1", "Test Buds", HeadphoneKind.BLUETOOTH)
    private val connected = HeadphoneConnectionState(listOf(buds))
    private val trusted = setOf(" test  BUDS ")
    private val config = MutableStateFlow(EarBriefingConfig(enabled = true))
    private val speaking = MutableStateFlow(false)
    private val statuses = mutableListOf<EarNotificationStatus>()
    private var outputs = HeadphoneConnectionState()
    private var reads = 0

    private fun TestScope.observe(updates: HeadphoneUpdates) = backgroundScope.launch {
        observeEarNotifications(config, updates.state, speaking, { updates.refresh() }) {
            statuses.add(it)
        }
    }

    private fun TestScope.monitor() = HeadphoneUpdates(backgroundScope, {
        reads++
        outputs
    }) { speaking.value = false }

    @Test
    fun connectionAndTrustChangesUpdateImmediatelyWithoutRestarting() = runTest {
        val updates = monitor()
        observe(updates)
        runCurrent()
        outputs = connected
        updates.onAdded()
        runCurrent()
        assertEquals(listOf(STANDBY, BLUETOOTH_UNTRUSTED), statuses)
        assertTrue(config.value.trustedBluetoothDevices.isEmpty())

        config.value = config.value.copy(trustedBluetoothDevices = trusted)
        runCurrent()
        speaking.value = true
        runCurrent()
        speaking.value = false
        runCurrent()
        config.value = config.value.copy(trustedBluetoothDevices = emptySet())
        runCurrent()
        updates.onDisconnect(noisy = false)
        runCurrent()
        assertEquals(
            listOf(STANDBY, BLUETOOTH_UNTRUSTED, READY, SPEAKING, READY, BLUETOOTH_UNTRUSTED, STANDBY),
            statuses
        )
    }

    @Test
    fun missedCallbacksRecoverInBothDirectionsAndDisableStopsRechecks() = runTest {
        config.value = config.value.copy(trustedBluetoothDevices = trusted)
        val observer = observe(monitor())
        runCurrent()
        outputs = connected
        advanceTimeBy(15_001)
        assertEquals(listOf(STANDBY, READY), statuses)
        advanceTimeBy(15_000)
        assertEquals(2, reads)
        assertEquals(listOf(STANDBY, READY), statuses)
        outputs = HeadphoneConnectionState()
        advanceTimeBy(15_000)
        assertEquals(listOf(STANDBY, READY, STANDBY), statuses)

        config.value = config.value.copy(enabled = false)
        runCurrent()
        assertTrue(observer.isCompleted)
        advanceTimeBy(30_000)
        assertEquals(3, reads)
    }

    @Test
    fun nameArrivingAfterConnectRetriesResolvesWithoutTrustingBlankNames() = runTest {
        config.value = config.value.copy(trustedBluetoothDevices = trusted)
        val updates = monitor()
        outputs = HeadphoneConnectionState(listOf(buds.copy(name = "")))
        updates.onAdded()
        observe(updates)
        advanceTimeBy(2_000)
        assertEquals(listOf(BLUETOOTH_UNTRUSTED), statuses)
        outputs = connected
        advanceTimeBy(15_000)
        assertEquals(listOf(BLUETOOTH_UNTRUSTED, READY), statuses)
    }

    @Test
    fun recheckCannotRestoreStaleHeadphonesDuringNoisyTransition() = runTest {
        config.value = config.value.copy(trustedBluetoothDevices = trusted)
        val updates = monitor()
        outputs = connected
        updates.refresh()
        observe(updates)
        advanceTimeBy(14_900)
        updates.onDisconnect(noisy = true)
        advanceTimeBy(200)
        assertEquals(listOf(READY, STANDBY), statuses)
        assertEquals(1, reads)
        outputs = HeadphoneConnectionState()
        advanceTimeBy(1_500)
        assertEquals(listOf(READY, STANDBY), statuses)
    }

    @Test
    fun wiredHeadphonesRemainReadyAlongsideUntrustedBluetooth() {
        val wired = ConnectedHeadphone("2", "USB", HeadphoneKind.WIRED)
        val headset = HeadphoneConnectionState(listOf(buds, wired))
        assertEquals(READY, earNotificationStatus(config.value, headset, speaking = false))
    }
}
