package dev.ian.noticlaw.ear

import dev.ian.noticlaw.domain.ear.HeadphoneConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Events and delayed reads run on the same serial dispatcher. Playback and UI may also
 * request snapshots, so serialize reads to prevent an older result overwriting a newer one.
 */
internal class HeadphoneUpdates(
    private val scope: CoroutineScope,
    private val readOutputs: () -> HeadphoneConnectionState,
    private val stopPlayback: () -> Unit
) {
    private val unavailable = HeadphoneConnectionState(routeVerified = false)
    private val current = MutableStateFlow(unavailable)
    val state = current.asStateFlow()
    private var pending: Job? = null

    @Volatile
    private var disconnecting = false

    @Synchronized
    fun refresh(): HeadphoneConnectionState {
        val snapshot = if (disconnecting) unavailable else readOutputs()
        current.value = if (disconnecting) unavailable else snapshot
        return current.value
    }

    fun onAdded() {
        pending?.cancel()
        disconnecting = false
        refresh()
        // Bluetooth ports can appear before their product names have settled.
        pending = scope.launch {
            delay(300)
            refresh()
            delay(1200)
            refresh()
        }
    }

    fun onDisconnect(noisy: Boolean) {
        disconnecting = true
        stopPlayback()
        pending?.cancel()
        // Stop first, then serialize invalidation with any snapshot already being read.
        synchronized(this) { current.value = unavailable }
        // NOISY may precede the actual route change. An add/remove event supersedes this
        // fallback. In the meantime even a fresh pre-speech read must not re-admit the old sink.
        pending = scope.launch {
            delay(if (noisy) 1500 else 300)
            disconnecting = false
            refresh()
        }
    }
}
