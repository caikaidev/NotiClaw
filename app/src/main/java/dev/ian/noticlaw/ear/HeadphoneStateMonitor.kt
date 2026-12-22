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
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.ian.noticlaw.domain.ear.ConnectedHeadphone
import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import dev.ian.noticlaw.domain.ear.HeadphoneKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Monitors wired and Bluetooth headphones without requiring BLUETOOTH_CONNECT.
 *
 * - Uses AudioManager.registerAudioDeviceCallback with 300ms debounce on connect flapping.
 * - Immediately fires unplug listeners on ACTION_AUDIO_BECOMING_NOISY or headphone removal.
 * - On Android 13+ (API 33+), performs a fail-closed route double-check via
 *   getAudioDevicesForAttributes so audio never leaks to the built-in speaker.
 */
class HeadphoneStateMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val disconnectListeners = CopyOnWriteArrayList<() -> Unit>()

    private val _state = MutableStateFlow(HeadphoneConnectionState())
    val state: StateFlow<HeadphoneConnectionState> = _state.asStateFlow()

    @Volatile
    private var started = false

    private val debouncedRefresh = Runnable { refreshSnapshot() }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { classifyHeadphone(it) != null }) {
                mainHandler.removeCallbacks(debouncedRefresh)
                mainHandler.postDelayed(debouncedRefresh, DEBOUNCE_MILLIS)
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val headphoneRemoved = removedDevices.any { classifyHeadphone(it) != null }
            if (headphoneRemoved) {
                // Stop active speech immediately; never debounce unplug events.
                mainHandler.removeCallbacks(debouncedRefresh)
                refreshSnapshot()
                Timber.i("event=ear_headphone_removed count=%d", removedDevices.size)
                notifyDisconnect()
            }
        }
    }

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                Timber.i("event=ear_audio_becoming_noisy")
                refreshSnapshot()
                notifyDisconnect()
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        refreshSnapshot()
        runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler)
            ContextCompat.registerReceiver(
                appContext,
                becomingNoisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure {
            Timber.w(it, "event=ear_headphone_monitor_start_failed")
        }
    }

    fun addDisconnectListener(listener: () -> Unit) {
        disconnectListeners.addIfAbsent(listener)
    }

    fun refreshSnapshot(): HeadphoneConnectionState {
        val manager = audioManager
        if (manager == null) {
            val unavailable = HeadphoneConnectionState(routeVerified = false)
            _state.value = unavailable
            return unavailable
        }
        val devices = runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .mapNotNull(::toConnectedHeadphone)
                .distinctBy { "${it.kind}:${it.normalizedName.lowercase()}" }
        }.getOrElse { failure ->
            Timber.w(failure, "event=ear_headphone_snapshot_failed")
            val failClosed = HeadphoneConnectionState(routeVerified = false)
            _state.value = failClosed
            return failClosed
        }
        val snapshot = HeadphoneConnectionState(
            connectedDevices = devices,
            routedToSpeaker = false,
            routeVerified = true
        )
        _state.value = snapshot
        return snapshot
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
                routeVerified = !routesToBuiltInSpeaker && routedHeadphones.isNotEmpty()
            )
            if (routesToBuiltInSpeaker || !routedState.hasEligibleOutput(trustedBluetoothNames)) {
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
        val fallbackName = when (kind) {
            HeadphoneKind.WIRED -> "Wired headphones"
            HeadphoneKind.BLUETOOTH -> "Bluetooth audio"
        }
        val displayName = ConnectedHeadphone.normalizeDeviceName(rawName.ifEmpty { fallbackName })
        return ConnectedHeadphone(
            id = "${device.id}:${device.type}",
            name = displayName,
            kind = kind
        )
    }

    private fun classifyHeadphone(device: AudioDeviceInfo): HeadphoneKind? {
        if (!device.isSink) return null
        return when (device.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> HeadphoneKind.WIRED

            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> HeadphoneKind.BLUETOOTH

            else -> {
                val isHearingAid = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                    device.type == AudioDeviceInfo.TYPE_HEARING_AID
                val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                if (isHearingAid || isBleHeadset) HeadphoneKind.BLUETOOTH else null
            }
        }
    }

    private companion object {
        const val DEBOUNCE_MILLIS = 300L
    }
}
