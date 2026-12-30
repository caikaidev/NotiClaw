package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.EarBriefingConfig
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class EarNotificationStatus {
    STANDBY, BLUETOOTH_UNTRUSTED, READY, SPEAKING
}

// Connection and permission to speak are separate. Never put device names on the lock screen.
internal fun earNotificationStatus(
    config: EarBriefingConfig,
    headset: HeadphoneConnectionState,
    speaking: Boolean
): EarNotificationStatus = when {
    headset.hasEligibleOutput(config.trustedBluetoothDevices) ->
        if (speaking) EarNotificationStatus.SPEAKING else EarNotificationStatus.READY
    headset.connectedDevices.any { it.kind == HeadphoneKind.BLUETOOTH } ->
        EarNotificationStatus.BLUETOOTH_UNTRUSTED
    else -> EarNotificationStatus.STANDBY
}

private const val OUTPUT_RECHECK_MILLIS = 15_000L

/** Observe until briefing is disabled or the service scope is cancelled. */
internal suspend fun observeEarNotifications(
    config: StateFlow<EarBriefingConfig>,
    headset: StateFlow<HeadphoneConnectionState>,
    speaking: StateFlow<Boolean>,
    refreshOutputs: () -> Unit,
    notify: (EarNotificationStatus) -> Unit
) = coroutineScope {
    // A callback may be missed or the Bluetooth name may arrive after the short connect retries.
    // Reconcile only while the foreground service is active, without waking a sleeping device.
    val recheck = launch {
        while (isActive) {
            delay(OUTPUT_RECHECK_MILLIS)
            refreshOutputs()
        }
    }
    combine(config, headset, speaking) { settings, outputs, active ->
        settings.enabled to earNotificationStatus(settings, outputs, active)
    }.takeWhile { (enabled, _) -> enabled }
        .distinctUntilChanged()
        .collect { (_, status) -> notify(status) }
    recheck.cancel()
}
