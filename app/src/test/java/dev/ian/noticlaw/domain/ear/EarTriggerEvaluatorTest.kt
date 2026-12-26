package dev.ian.noticlaw.domain.ear

import org.junit.Assert.assertEquals
import org.junit.Test

class EarTriggerEvaluatorTest {

    private val enabledConfig = EarBriefingConfig(
        enabled = true,
        onlyWhenLockedOrScreenOff = true,
        trustedBluetoothDevices = setOf("AirPods Pro", "Sony WH-1000XM5")
    )

    private val wiredState = HeadphoneConnectionState(
        connectedDevices = listOf(
            ConnectedHeadphone(id = "1:3", name = "USB-C Headset", kind = HeadphoneKind.WIRED)
        ),
        routedToSpeaker = false,
        routeVerified = true
    )

    private val trustedBluetoothState = HeadphoneConnectionState(
        connectedDevices = listOf(
            ConnectedHeadphone(id = "2:8", name = "  airpods   pro ", kind = HeadphoneKind.BLUETOOTH)
        ),
        routedToSpeaker = false,
        routeVerified = true
    )

    private val untrustedBluetoothState = HeadphoneConnectionState(
        connectedDevices = listOf(
            ConnectedHeadphone(id = "3:8", name = "Car Audio", kind = HeadphoneKind.BLUETOOTH)
        ),
        routedToSpeaker = false,
        routeVerified = true
    )

    @Test
    fun allowsWiredHeadphonesWhenScreenOffAndAudioIdle() {
        val result = EarTriggerEvaluator.evaluate(
            config = enabledConfig,
            headphoneState = wiredState,
            isLockedOrScreenOff = true,
            audioEnvironment = AudioEnvironmentStatus.IDLE
        )
        assertEquals(EarTriggerDecision.Allow, result)
    }

    @Test
    fun allowsTrustedBluetoothHeadphonesNormalizedCaseInsensitively() {
        val result = EarTriggerEvaluator.evaluate(
            config = enabledConfig,
            headphoneState = trustedBluetoothState,
            isLockedOrScreenOff = true,
            audioEnvironment = AudioEnvironmentStatus.IDLE
        )
        assertEquals(EarTriggerDecision.Allow, result)
    }

    @Test
    fun skipsWhenDisabled() {
        val result = EarTriggerEvaluator.evaluate(
            config = enabledConfig.copy(enabled = false),
            headphoneState = wiredState,
            isLockedOrScreenOff = true,
            audioEnvironment = AudioEnvironmentStatus.IDLE
        )
        assertEquals(EarTriggerDecision.Skip(EarSkipReason.DISABLED), result)
    }

    @Test
    fun skipsUntrustedBluetoothCarOrSpeaker() {
        val result = EarTriggerEvaluator.evaluate(
            config = enabledConfig,
            headphoneState = untrustedBluetoothState,
            isLockedOrScreenOff = true,
            audioEnvironment = AudioEnvironmentStatus.IDLE
        )
        assertEquals(EarTriggerDecision.Skip(EarSkipReason.UNTRUSTED_BLUETOOTH_ONLY), result)
    }

    @Test
    fun skipsWhenNoHeadphonesConnected() {
        val result = EarTriggerEvaluator.evaluate(
            config = enabledConfig,
            headphoneState = HeadphoneConnectionState(),
            isLockedOrScreenOff = true,
            audioEnvironment = AudioEnvironmentStatus.IDLE
        )
        assertEquals(EarTriggerDecision.Skip(EarSkipReason.NO_ELIGIBLE_HEADPHONE), result)
    }

    @Test
    fun skipsWhenAudioRoutesToBuiltInSpeakerOrUnverified() {
        val speakerLeak = wiredState.copy(routedToSpeaker = true)
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.ROUTE_NOT_HEADPHONE),
            EarTriggerEvaluator.evaluate(enabledConfig, speakerLeak, true, AudioEnvironmentStatus.IDLE)
        )
        val unverified = wiredState.copy(routeVerified = false)
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.ROUTE_NOT_HEADPHONE),
            EarTriggerEvaluator.evaluate(enabledConfig, unverified, true, AudioEnvironmentStatus.IDLE)
        )
    }

    @Test
    fun respectsScreenOffRequirement() {
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.SCREEN_ON),
            EarTriggerEvaluator.evaluate(enabledConfig, wiredState, false, AudioEnvironmentStatus.IDLE)
        )
        assertEquals(
            EarTriggerDecision.Allow,
            EarTriggerEvaluator.evaluate(
                enabledConfig.copy(onlyWhenLockedOrScreenOff = false),
                wiredState,
                false,
                AudioEnvironmentStatus.IDLE
            )
        )
    }

    @Test
    fun skipsWithoutPreemptingDuringActiveMediaCallNavigationOrUnverifiableState() {
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.ACTIVE_MEDIA),
            EarTriggerEvaluator.evaluate(enabledConfig, wiredState, true, AudioEnvironmentStatus.ACTIVE_MEDIA)
        )
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.ACTIVE_CALL),
            EarTriggerEvaluator.evaluate(enabledConfig, wiredState, true, AudioEnvironmentStatus.ACTIVE_CALL)
        )
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.ACTIVE_NAVIGATION),
            EarTriggerEvaluator.evaluate(enabledConfig, wiredState, true, AudioEnvironmentStatus.ACTIVE_NAVIGATION)
        )
        assertEquals(
            EarTriggerDecision.Skip(EarSkipReason.AUDIO_STATE_UNVERIFIABLE),
            EarTriggerEvaluator.evaluate(enabledConfig, wiredState, true, AudioEnvironmentStatus.UNVERIFIABLE)
        )
    }
}
