package dev.ian.noticlaw.ear

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import dev.ian.noticlaw.domain.ear.ConnectedHeadphone
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList

/** Process-wide audio output monitor. No Bluetooth pairing or discovery permissions needed. */
class HeadphoneStateMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    // Keep unplug handling independent of UI work, including while the screen is locked.
    private val handler = Handler(HandlerThread("EarOutputs").apply { start() }.looper)
    private val disconnectListeners = CopyOnWriteArrayList<() -> Unit>()
    private val updates = HeadphoneUpdates(
        CoroutineScope(handler.asCoroutineDispatcher()),
        ::readOutputs,
        ::notifyDisconnect
    )
    val state: StateFlow<HeadphoneConnectionState> = updates.state

    private var devicesRegistered = false
    private var noisyRegistered = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { classifyHeadphone(it) != null }) {
                updates.onAdded()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val headphoneRemoved = removedDevices.any { classifyHeadphone(it) != null }
            if (headphoneRemoved) {
                updates.onDisconnect(noisy = false)
                Timber.i("event=ear_headphone_removed count=%d", removedDevices.size)
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                updates.onDisconnect(noisy = true)
                Timber.i("event=ear_audio_becoming_noisy")
            }
        }
    }

    @Synchronized
    fun start() {
        // A failed registration must not disable the other signal or prevent later retries.
        if (!devicesRegistered && audioManager != null) {
            runCatching {
                audioManager.registerAudioDeviceCallback(deviceCallback, handler)
                devicesRegistered = true
            }.onFailure { Timber.w(it, "event=ear_device_callback_failed") }
        }
        if (!noisyRegistered) {
            runCatching {
                ContextCompat.registerReceiver(
                    appContext,
                    becomingNoisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                    null,
                    handler,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                noisyRegistered = true
            }.onFailure { Timber.w(it, "event=ear_noisy_receiver_failed") }
        }
        refreshSnapshot()
    }

    fun addDisconnectListener(listener: () -> Unit) {
        disconnectListeners.addIfAbsent(listener)
    }

    fun refreshSnapshot(): HeadphoneConnectionState = updates.refresh()

    private fun readOutputs(): HeadphoneConnectionState {
        val manager = audioManager ?: return HeadphoneConnectionState(routeVerified = false)
        return runCatching {
            val devices = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .mapNotNull(::toConnectedHeadphone)
                .distinctBy { it.id }
            HeadphoneConnectionState(connectedDevices = devices)
        }.getOrElse { failure ->
            Timber.w(failure, "event=ear_headphone_snapshot_failed")
            HeadphoneConnectionState(routeVerified = false)
        }
    }

    /**
     * Performs a fail-closed route verification immediately before speaking.
     * On API 33+, checks AudioManager.getAudioDevicesForAttributes to confirm the actual
     * output route is a wired or trusted Bluetooth headphone and NOT the built-in speaker.
     */
    fun verifyCurrentRoute(
        speechAttributes: AudioAttributes,
        trustedBluetoothNames: Set<String>
    ): HeadphoneConnectionState {
        val manager = audioManager ?: return HeadphoneConnectionState(routeVerified = false)
        val snapshot = refreshSnapshot()
        if (!snapshot.routeVerified || !snapshot.hasEligibleOutput(trustedBluetoothNames)) {
            return snapshot
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return snapshot
        }
        return runCatching {
            val routed = manager.getAudioDevicesForAttributes(speechAttributes)
            if (routed.isEmpty()) {
                return@runCatching snapshot.copy(routeVerified = false)
            }
            val routesToBuiltInSpeaker = routed.any { device ->
                device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER ||
                    device.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ||
                    device.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
            }
            val routedHeadphones = routed.mapNotNull(::toConnectedHeadphone)
            val routedState = HeadphoneConnectionState(
                connectedDevices = routedHeadphones,
                routedToSpeaker = routesToBuiltInSpeaker,
                // A second, unknown or untrusted sink could mirror the same speech.
                routeVerified = routedHeadphones.size == routed.size &&
                    routedHeadphones.all { it.isTrusted(trustedBluetoothNames) }
            )
            if (!routedState.routeVerified) {
                Timber.w(
                    "event=ear_route_blocked speaker=%s routedTypes=%s",
                    routesToBuiltInSpeaker,
                    routed.joinToString(",") { it.type.toString() }
                )
            }
            routedState
        }.getOrElse { failure ->
            Timber.w(failure, "event=ear_route_verify_failed")
            snapshot.copy(routeVerified = false)
        }
    }

    private fun notifyDisconnect() {
        disconnectListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    private fun toConnectedHeadphone(device: AudioDeviceInfo): ConnectedHeadphone? {
        val kind = classifyHeadphone(device) ?: return null
        val rawName = device.productName?.toString()?.trim().orEmpty()
        return ConnectedHeadphone(
            id = "${device.id}:${device.type}",
            name = ConnectedHeadphone.normalizeDeviceName(rawName),
            kind = kind
        )
    }

    private fun classifyHeadphone(device: AudioDeviceInfo): HeadphoneKind? =
        headphoneKind(device.type, device.isSink)
}

// AudioDeviceInfo types are stable integer constants. Older releases simply never report
// newer types (notably TYPE_BLE_HEADSET, available since API 31).
internal fun headphoneKind(type: Int, isSink: Boolean): HeadphoneKind? {
    if (!isSink) return null
    return when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE -> HeadphoneKind.WIRED

        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> HeadphoneKind.BLUETOOTH

        else -> null
    }
}
