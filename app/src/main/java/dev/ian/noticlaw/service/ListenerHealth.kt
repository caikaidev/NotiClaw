package dev.ian.noticlaw.service

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

data class ListenerHealthState(
    val connected: Boolean = false,
    val lastConnectedAt: Long? = null,
    val lastDisconnectedAt: Long? = null,
    val lastEventAt: Long? = null,
    val rebindRequests: Int = 0
)

/** Process-wide view of the notification listener connection, for self-recovery and the status page. */
object ListenerHealth {
    private val _state = MutableStateFlow(ListenerHealthState())
    val state: StateFlow<ListenerHealthState> = _state.asStateFlow()

    fun onConnected(now: Long = System.currentTimeMillis()) {
        _state.value = _state.value.copy(connected = true, lastConnectedAt = now)
    }

    fun onDisconnected(now: Long = System.currentTimeMillis()) {
        _state.value = _state.value.copy(connected = false, lastDisconnectedAt = now)
    }

    fun onEvent(now: Long = System.currentTimeMillis()) {
        val current = _state.value
        // A delivered notification proves the binding even if onListenerConnected was missed.
        _state.value = current.copy(connected = true, lastEventAt = now)
    }

    /**
     * Asks the system to bind the listener again. OEM task killers can leave the
     * permission granted but the binding gone until the next reboot.
     */
    fun requestRebind(context: Context) {
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, NotiGatewayService::class.java))
        }.onSuccess {
            _state.value = _state.value.copy(rebindRequests = _state.value.rebindRequests + 1)
            Timber.i("event=listener_rebind_requested")
        }.onFailure { Timber.w(it, "event=listener_rebind_failed") }
    }
}
