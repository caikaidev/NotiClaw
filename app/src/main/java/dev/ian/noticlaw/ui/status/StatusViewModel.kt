package dev.ian.noticlaw.ui.status

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.ian.noticlaw.BuildConfig
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.service.KeepAliveService
import dev.ian.noticlaw.service.ListenerConnection
import dev.ian.noticlaw.service.ListenerHealth
import dev.ian.noticlaw.service.ListenerHealthPolicy
import dev.ian.noticlaw.ui.onboarding.PermissionStatusReader
import dev.ian.noticlaw.ui.onboarding.PermissionStep
import dev.ian.noticlaw.ui.utils.PermissionUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private data class SystemSnapshot(
    val listenerPermission: Boolean = false,
    val canPostNotifications: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val smsPermissionGranted: Boolean = false
)

data class StatusUiState(
    val entries: List<StatusEntry> = emptyList(),
    val queue: ForwardQueueCounts = ForwardQueueCounts(),
    val keepAliveEnabled: Boolean = false,
    val retryMessage: Int? = null
)

class StatusViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NotiClawApp
    private val snapshot = MutableStateFlow(SystemSnapshot())
    private val retried = MutableStateFlow<Int?>(null)

    /**
     * Re-evaluates the listener while it is CONNECTING, so the grace period ends on
     * screen without waiting for another event.
     */
    private val listenerConnection: Flow<ListenerConnection> = combine(
        ListenerHealth.state,
        clock()
    ) { health, now -> ListenerHealthPolicy.assess(health, now) }.distinctUntilChanged()

    val state: StateFlow<StatusUiState> = combine(
        snapshot,
        listenerConnection,
        app.forwardConfigStore.config,
        app.forwardQueueCounts,
        app.reliabilityConfigStore.config
    ) { system, connection, forward, queue, reliability ->
        val inputs = StatusInputs(
            listenerPermission = system.listenerPermission,
            listenerConnection = connection,
            canPostNotifications = system.canPostNotifications,
            ignoringBatteryOptimizations = system.ignoringBatteryOptimizations,
            keepAliveEnabled = reliability.keepAliveEnabled,
            forwardingEnabled = forward.egressAllowed,
            forwardTargetsConfigured = forward.rule.targets.any(forward::isConfigured),
            smsPermissionGranted = system.smsPermissionGranted,
            queue = queue,
            acknowledged = reliability.acknowledgedOemSettings
        )
        StatusUiState(
            entries = StatusReport.build(inputs),
            queue = queue,
            keepAliveEnabled = reliability.keepAliveEnabled
        )
    }.combine(retried) { state, message -> state.copy(retryMessage = message) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatusUiState())

    /** System permissions have no change callbacks, so the screen calls this on resume. */
    fun refresh() {
        val context = getApplication<Application>()
        val granted = PermissionStatusReader.granted(context)
        val listenerPermission = PermissionUtils.isNotificationListenerEnabled(context)
        // The in-process flag is lost with the process; asking for a rebind either
        // brings back a binding the OEM dropped or is a no-op for a live one.
        if (ListenerHealthPolicy.shouldAutoRebind(
                ListenerHealth.state.value,
                listenerPermission,
                System.currentTimeMillis()
            )
        ) {
            ListenerHealth.requestRebind(context)
        }
        snapshot.value = SystemSnapshot(
            listenerPermission = listenerPermission,
            canPostNotifications = PermissionStep.POST_NOTIFICATIONS in granted,
            ignoringBatteryOptimizations = PermissionStep.BATTERY_OPTIMIZATION in granted,
            smsPermissionGranted = BuildConfig.SMS_BROADCAST_ENABLED && listOf(
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.READ_PHONE_STATE
            ).all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        )
    }

    fun setKeepAlive(enabled: Boolean) {
        app.reliabilityConfigStore.setKeepAlive(enabled)
        KeepAliveService.sync(getApplication(), enabled)
    }

    fun setAcknowledged(check: StatusCheck, acknowledged: Boolean) {
        app.reliabilityConfigStore.setAcknowledged(check.name, acknowledged)
    }

    fun reconnectListener() {
        ListenerHealth.forceRebind(getApplication())
    }

    private fun clock(): Flow<Long> = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(CLOCK_TICK_MILLIS)
        }
    }

    fun retryQueueNow() {
        viewModelScope.launch {
            val items = app.forwardQueue.retryAllNow()
            items.forEach(app.forwardScheduler::schedule)
            app.forwardScheduler.recoverNow()
            retried.value = items.size
        }
    }

    private companion object {
        const val CLOCK_TICK_MILLIS = 2_000L
    }
}
