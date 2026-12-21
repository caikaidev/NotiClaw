package dev.ian.noticlaw.service

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

data class ListenerHealthState(
    /** True once this process has seen onListenerConnected or a posted notification. */
    val connected: Boolean = false,
    /** Persisted across process restarts. */
    val lastConnectedAt: Long? = null,
    /** Persisted across process restarts. */
    val lastDisconnectedAt: Long? = null,
    val lastEventAt: Long? = null,
    val rebindRequests: Int = 0,
    val lastRebindRequestedAt: Long? = null,
    val processStartedAt: Long = System.currentTimeMillis()
)

enum class ListenerConnection {
    CONNECTED,

    /** Not confirmed yet, but a (re)bind is expected to land shortly; not a problem to report. */
    CONNECTING,
    DISCONNECTED
}

/**
 * Decides what the status page and keep-alive notification show for the listener.
 *
 * The in-process flag starts false in every new process, and the system binds the
 * listener a moment after the process starts, so a bare `connected == false` right
 * after a restart is not evidence of a lost binding.
 */
object ListenerHealthPolicy {
    /** How long a requested rebind may take before the binding is reported lost. */
    const val REBIND_GRACE_MILLIS = 20_000L

    /** How long a new process waits for the system to rebind a listener that was connected before. */
    const val STARTUP_GRACE_MILLIS = 20_000L

    fun assess(state: ListenerHealthState, now: Long): ListenerConnection {
        if (state.connected) return ListenerConnection.CONNECTED
        if (isRebindPending(state, now)) return ListenerConnection.CONNECTING
        val lastConnected = state.lastConnectedAt
        val lastDisconnected = state.lastDisconnectedAt
        val lastRecordIsConnect = lastConnected != null &&
            (lastDisconnected == null || lastConnected > lastDisconnected)
        if (lastRecordIsConnect && now - state.processStartedAt in 0 until STARTUP_GRACE_MILLIS) {
            return ListenerConnection.CONNECTING
        }
        return ListenerConnection.DISCONNECTED
    }

    fun isRebindPending(state: ListenerHealthState, now: Long): Boolean {
        val requestedAt = state.lastRebindRequestedAt ?: return false
        return now - requestedAt in 0 until REBIND_GRACE_MILLIS
    }

    /** True when the page should ask the system to bind again on its own. */
    fun shouldAutoRebind(state: ListenerHealthState, permissionGranted: Boolean, now: Long): Boolean =
        permissionGranted && !state.connected && !isRebindPending(state, now)
}

/** Process-wide view of the notification listener connection, for self-recovery and the status page. */
object ListenerHealth {
    private val _state = MutableStateFlow(ListenerHealthState())
    val state: StateFlow<ListenerHealthState> = _state.asStateFlow()
    private var preferences: SharedPreferences? = null

    /** Loads the last recorded connect / disconnect times so a new process starts from them. */
    fun init(context: Context) {
        val prefs = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences = prefs
        val processStartedAt = System.currentTimeMillis() -
            (SystemClock.elapsedRealtime() - processStartElapsed()).coerceAtLeast(0L)
        _state.value = _state.value.copy(
            lastConnectedAt = _state.value.lastConnectedAt ?: prefs.getTimestamp(KEY_LAST_CONNECTED),
            lastDisconnectedAt = _state.value.lastDisconnectedAt ?: prefs.getTimestamp(KEY_LAST_DISCONNECTED),
            lastEventAt = _state.value.lastEventAt ?: prefs.getTimestamp(KEY_LAST_EVENT),
            processStartedAt = processStartedAt
        )
    }

    fun assess(now: Long = System.currentTimeMillis()): ListenerConnection =
        ListenerHealthPolicy.assess(_state.value, now)

    fun onConnected(now: Long = System.currentTimeMillis()) {
        _state.value = _state.value.copy(connected = true, lastConnectedAt = now)
        preferences?.edit { putLong(KEY_LAST_CONNECTED, now) }
    }

    fun onDisconnected(now: Long = System.currentTimeMillis()) {
        _state.value = _state.value.copy(connected = false, lastDisconnectedAt = now)
        preferences?.edit { putLong(KEY_LAST_DISCONNECTED, now) }
    }

    fun onEvent(now: Long = System.currentTimeMillis()) {
        val current = _state.value
        // A delivered notification proves the binding even if onListenerConnected was missed.
        val recordConnect = !current.connected
        _state.value = current.copy(
            connected = true,
            lastEventAt = now,
            lastConnectedAt = if (recordConnect) now else current.lastConnectedAt
        )
        val lastPersistedEvent = current.lastEventAt ?: 0L
        if (recordConnect || now - lastPersistedEvent >= EVENT_PERSIST_INTERVAL_MILLIS) {
            preferences?.edit {
                putLong(KEY_LAST_EVENT, now)
                if (recordConnect) putLong(KEY_LAST_CONNECTED, now)
            }
        }
    }

    /**
     * Asks the system to bind the listener again. OEM task killers can leave the
     * permission granted but the binding gone until the next reboot.
     */
    fun requestRebind(context: Context, now: Long = System.currentTimeMillis()) {
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, NotiGatewayService::class.java))
        }.onSuccess {
            _state.value = _state.value.copy(
                rebindRequests = _state.value.rebindRequests + 1,
                lastRebindRequestedAt = now
            )
            Timber.i("event=listener_rebind_requested")
        }.onFailure { Timber.w(it, "event=listener_rebind_failed") }
    }

    /**
     * Stronger repair for a binding the system still believes is alive, where
     * [requestRebind] is a no-op: toggling the component makes the system drop
     * and re-create the binding. Only used when the listener is not connected.
     */
    fun forceRebind(context: Context) {
        if (_state.value.connected) {
            requestRebind(context)
            return
        }
        val component = ComponentName(context, NotiGatewayService::class.java)
        runCatching {
            val packageManager = context.packageManager
            packageManager.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            packageManager.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            Timber.i("event=listener_component_toggled")
        }.onFailure { Timber.w(it, "event=listener_component_toggle_failed") }
        requestRebind(context)
    }

    private fun SharedPreferences.getTimestamp(key: String): Long? =
        if (contains(key)) getLong(key, 0L).takeIf { it > 0L } else null

    private fun processStartElapsed(): Long = android.os.Process.getStartElapsedRealtime()

    private const val PREFERENCES_NAME = "listener_health"
    private const val KEY_LAST_CONNECTED = "last_connected_at"
    private const val KEY_LAST_DISCONNECTED = "last_disconnected_at"
    private const val KEY_LAST_EVENT = "last_event_at"
    private const val EVENT_PERSIST_INTERVAL_MILLIS = 60_000L
}
