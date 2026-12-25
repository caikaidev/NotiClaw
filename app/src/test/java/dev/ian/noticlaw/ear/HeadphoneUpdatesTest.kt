package dev.ian.noticlaw.ear

import android.media.AudioDeviceInfo
import dev.ian.noticlaw.domain.ear.AudioEnvironmentStatus
import dev.ian.noticlaw.domain.ear.ConnectedHeadphone
import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.EarSkipReason
import dev.ian.noticlaw.domain.ear.EarTriggerDecision
import dev.ian.noticlaw.domain.ear.EarTriggerEvaluator
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeadphoneUpdatesTest {
    private val buds = ConnectedHeadphone("1", "Test Buds", HeadphoneKind.BLUETOOTH)
    private val connected = HeadphoneConnectionState(listOf(buds))
    private val trusted = setOf("  test   BUDS ")
    private var outputs = connected
    private val events = mutableListOf<String>()

    private fun read(): HeadphoneConnectionState {
        events.add("read")
        return outputs
    }

    @Test
    fun recognizesBluetoothAndWiredOutputsButNotInputsOrBleSpeakers() {
        for (type in listOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET
        )) {
            assertEquals(HeadphoneKind.BLUETOOTH, headphoneKind(type, isSink = true))
            assertNull(headphoneKind(type, isSink = false))
        }
        assertEquals(HeadphoneKind.WIRED, headphoneKind(AudioDeviceInfo.TYPE_WIRED_HEADSET, true))
        assertEquals(HeadphoneKind.WIRED, headphoneKind(AudioDeviceInfo.TYPE_USB_HEADSET, true))
        assertNull(headphoneKind(AudioDeviceInfo.TYPE_BLE_SPEAKER, true))
        assertNull(headphoneKind(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, true))
        assertNull(headphoneKind(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true))
    }

    @Test
    fun lateNameBecomesTrustedWithoutEnablingBriefing() = runTest {
        val updates = HeadphoneUpdates(this, ::read) { events.add("stop") }
        outputs = HeadphoneConnectionState(listOf(buds.copy(name = "")))
        updates.onAdded()
        assertFalse(updates.state.value.hasEligibleOutput(setOf("", "Bluetooth audio")))
        advanceTimeBy(500)
        outputs = connected
        advanceUntilIdle()
        val state = updates.state.value
        assertEquals(listOf(buds), state.trustedBluetoothDevices(trusted))
        assertEquals(listOf("read", "read", "read"), events)
        val config = EarBriefingConfig(enabled = false, trustedBluetoothDevices = trusted)
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.DISABLED),
            EarTriggerEvaluator.evaluate(config, state, true, AudioEnvironmentStatus.IDLE)
        )
        assertFalse(state.hasEligibleOutput(emptySet()))
    }

    @Test
    fun removalStopsBeforeReadingAndCancelsPendingConnectRefresh() = runTest {
        val updates = HeadphoneUpdates(this, ::read) { events.add("stop") }
        updates.onAdded()
        updates.onDisconnect(noisy = false)
        assertEquals(listOf("read", "stop"), events)
        assertFalse(updates.state.value.routeVerified)
        assertFalse(updates.refresh().hasEligibleOutput(trusted))
        outputs = HeadphoneConnectionState()
        advanceUntilIdle()
        assertEquals(listOf("read", "stop", "read"), events)
        assertEquals(outputs, updates.state.value)
    }

    @Test
    fun noisyAloneBlocksStaleOutputUntilRecheck() = runTest {
        val updates = HeadphoneUpdates(this, ::read) { events.add("stop") }
        updates.refresh()
        updates.onDisconnect(noisy = true)
        assertEquals(listOf("read", "stop"), events)
        advanceTimeBy(1000)
        assertFalse(updates.refresh().routeVerified)
        outputs = HeadphoneConnectionState()
        advanceUntilIdle()
        assertEquals(outputs, updates.state.value)
    }

    @Test
    fun rapidReconnectReplacesNoisyAndRemovalTimersAndReevaluatesTrust() = runTest {
        val updates = HeadphoneUpdates(this, ::read) { events.add("stop") }
        updates.onDisconnect(noisy = true)
        updates.onDisconnect(noisy = false)
        outputs = HeadphoneConnectionState(listOf(buds.copy(id = "2", name = "Other")))
        updates.onAdded()
        assertFalse(updates.state.value.hasEligibleOutput(trusted))
        advanceUntilIdle()
        assertEquals(listOf("stop", "stop", "read", "read", "read"), events)
        outputs = HeadphoneConnectionState(listOf(buds.copy(id = "3")))
        assertTrue(updates.refresh().hasEligibleOutput(trusted))
        assertEquals("3", updates.state.value.trustedBluetoothDevices(trusted).single().id)
    }
}
