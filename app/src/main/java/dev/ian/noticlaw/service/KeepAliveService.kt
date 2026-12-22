package dev.ian.noticlaw.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.ian.noticlaw.MainActivity
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.ear.EarPlaybackService
import dev.ian.noticlaw.forward.ForwardQueueCounts
import dev.ian.noticlaw.ui.utils.PermissionUtils
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Optional foreground service that keeps the process alive on ROMs such as
 * OriginOS that kill background apps, and periodically repairs the notification
 * listener binding. It does no work of its own beyond that.
 */
class KeepAliveService : Service() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Timber.e(throwable, "event=keep_alive_coroutine_error")
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    private var watchJob: Job? = null
    private var current: Notification? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as NotiClawApp
        startInForeground(
            current ?: buildNotification(
                ForwardQueueCounts(),
                forwarding = app.forwardConfigStore.config.value.egressAllowed,
                listenerConnected = ListenerHealth.assess() != ListenerConnection.DISCONNECTED ||
                    !PermissionUtils.isNotificationListenerEnabled(this)
            )
        )
        if (watchJob?.isActive != true) watchJob = scope.launch { watch() }
        app.warmUpLocalModel(reason = "keep_alive")
        return START_STICKY
    }

    private suspend fun watch() {
        val app = application as NotiClawApp
        scope.launch {
            combine(
                app.forwardQueueCounts,
                app.forwardConfigStore.config,
                ListenerHealth.state
            ) { counts, config, health ->
                val connected = ListenerHealthPolicy.assess(health, System.currentTimeMillis()) !=
                    ListenerConnection.DISCONNECTED
                Triple(counts, config.egressAllowed, connected)
            }.distinctUntilChanged().collect { (counts, forwarding, connected) ->
                val manager = getSystemService(NotificationManager::class.java)
                val notification = buildNotification(counts, forwarding, connected)
                current = notification
                runCatching { manager.notify(NOTIFICATION_ID, notification) }
            }
        }
        while (scope.isActive) {
            // Waits first so a listener that is still binding after process start is not disturbed.
            delay(WATCHDOG_INTERVAL_MILLIS)
            val health = ListenerHealth.state.value
            if (PermissionUtils.isNotificationListenerEnabled(this) && !health.connected) {
                // A plain rebind is a no-op when the system still holds a dead binding,
                // so escalate if the previous watchdog round did not bring it back.
                if (health.rebindRequests > 0) {
                    ListenerHealth.forceRebind(this)
                } else {
                    ListenerHealth.requestRebind(this)
                }
            }
            if (app.earConfigStore.config.value.enabled && !EarPlaybackService.isRunning) {
                EarPlaybackService.sync(this, true)
            }
        }
    }

    private fun startInForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (failure: RuntimeException) {
            // Background start restrictions; the rest of the app keeps working without it.
            Timber.w(failure, "event=keep_alive_start_foreground_failed")
            stopSelf()
        }
    }

    private fun buildNotification(
        counts: ForwardQueueCounts,
        forwarding: Boolean,
        listenerConnected: Boolean
    ): Notification {
        ensureChannel(this)
        val text = when {
            !listenerConnected -> getString(R.string.keep_alive_text_listener_lost)
            forwarding && counts.waiting > 0 -> resources.getQuantityString(R.plurals.keep_alive_text_pending, counts.waiting, counts.waiting)
            forwarding && counts.failed > 0 -> resources.getQuantityString(R.plurals.keep_alive_text_failed, counts.failed, counts.failed)
            forwarding -> getString(R.string.keep_alive_text_forwarding)
            else -> getString(R.string.keep_alive_text_listening)
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_OPEN_STATUS, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(getString(R.string.keep_alive_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        Timber.i("event=keep_alive_destroyed")
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "noticlaw_keep_alive"
        private const val NOTIFICATION_ID = 4101
        private const val WATCHDOG_INTERVAL_MILLIS = 3 * 60_000L

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.keep_alive_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.keep_alive_channel_desc)
                    setShowBadge(false)
                }
            )
        }

        /** Starts or stops the service to match the user's setting. Never throws. */
        fun sync(context: Context, enabled: Boolean) {
            val intent = Intent(context, KeepAliveService::class.java)
            if (!enabled) {
                context.stopService(intent)
                return
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (failure: RuntimeException) {
                // ForegroundServiceStartNotAllowedException from a background start on Android 12+.
                Timber.w(failure, "event=keep_alive_start_denied")
            }
        }
    }
}
