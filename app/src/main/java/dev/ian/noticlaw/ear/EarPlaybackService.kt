package dev.ian.noticlaw.ear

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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated `mediaPlayback` foreground service for Ear Briefing.
 *
 * Kept separate from [dev.ian.noticlaw.service.KeepAliveService] (`specialUse`) so
 * Android 15/16 (`targetSdk = 36`) permits background audio focus requests while
 * leaving KeepAliveService's existing responsibilities untouched.
 */
class EarPlaybackService : Service() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Timber.e(throwable, "event=ear_service_coroutine_error")
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    private var observeJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as NotiClawApp
        val startedAsForeground = intent?.getBooleanExtra(EXTRA_STARTED_AS_FOREGROUND, false) == true
        when (intent?.action) {
            ACTION_STOP_SPEAKING -> {
                app.earBriefingCoordinator.stopImmediate("notification_stop")
                return if (runningFlag.get()) START_STICKY else START_NOT_STICKY
            }
            ACTION_DISABLE_BRIEFING -> {
                app.earBriefingCoordinator.setEnabledFromUser(false)
                if (startedAsForeground && !runningFlag.get()) {
                    startInForeground(buildNotification(EarNotificationStatus.STANDBY))
                }
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (!app.earConfigStore.config.value.enabled) {
            // If Android invoked us via startForegroundService, satisfy startForeground before stopSelf
            // to prevent Android 12+ ForegroundServiceDidNotStartInTimeException crashes.
            if (startedAsForeground && !runningFlag.get()) {
                startInForeground(buildNotification(EarNotificationStatus.STANDBY))
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val initial = earNotificationStatus(
            app.earConfigStore.config.value,
            app.headphoneStateMonitor.refreshSnapshot(),
            app.earBriefingCoordinator.isSpeaking.value
        )
        if (!startInForeground(buildNotification(initial))) {
            return START_NOT_STICKY
        }
        runningFlag.set(true)
        Timber.i("event=ear_service_started restarted=%s", intent == null)

        if (observeJob?.isActive != true) {
            observeJob = scope.launch {
                val manager = getSystemService(NotificationManager::class.java)
                observeEarNotifications(
                    app.earConfigStore.config,
                    app.headphoneStateMonitor.state,
                    app.earBriefingCoordinator.isSpeaking,
                    refreshOutputs = { app.headphoneStateMonitor.refreshSnapshot() }
                ) { status ->
                    val notification = buildNotification(status)
                    runCatching { manager.notify(NOTIFICATION_ID, notification) }
                        .onFailure { Timber.w(it, "event=ear_notification_update_failed") }
                }
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startInForeground(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (failure: RuntimeException) {
            // Android 12+/15+ background FGS restriction: degrade gracefully without crashing.
            Timber.w(failure, "event=ear_service_start_foreground_failed")
            stopSelf()
            false
        }
    }

    private fun buildNotification(status: EarNotificationStatus): Notification {
        ensureChannel(this)
        val text = getString(
            when (status) {
                EarNotificationStatus.SPEAKING -> R.string.ear_service_text_speaking
                EarNotificationStatus.READY -> R.string.ear_service_text_headset_ready
                EarNotificationStatus.BLUETOOTH_UNTRUSTED -> R.string.ear_service_text_bt_untrusted
                EarNotificationStatus.STANDBY -> R.string.ear_service_text_standby
            }
        )
        val openSettingsIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EarPlaybackService::class.java).setAction(ACTION_STOP_SPEAKING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val disableIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, EarPlaybackService::class.java).setAction(ACTION_DISABLE_BRIEFING),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(getString(R.string.ear_service_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openSettingsIntent)
            .addAction(0, getString(R.string.ear_service_action_stop), stopIntent)
            .addAction(0, getString(R.string.ear_service_action_turn_off), disableIntent)
            .build()
    }

    override fun onDestroy() {
        runningFlag.set(false)
        scope.cancel()
        Timber.i("event=ear_service_destroyed")
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "noticlaw_ear_briefing"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_STOP_SPEAKING = "dev.ian.noticlaw.ear.STOP_SPEAKING"
        private const val ACTION_DISABLE_BRIEFING = "dev.ian.noticlaw.ear.DISABLE_BRIEFING"
        private const val EXTRA_STARTED_AS_FOREGROUND = "dev.ian.noticlaw.ear.STARTED_AS_FOREGROUND"
        private val runningFlag = AtomicBoolean(false)

        val isRunning: Boolean
            get() = runningFlag.get()

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.ear_service_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = context.getString(R.string.ear_service_channel_desc)
                    setShowBadge(false)
                }
            )
        }

        /**
         * Starts or stops the mediaPlayback foreground service to match user preference.
         * Never throws on background start restrictions.
         */
        fun sync(context: Context, enabled: Boolean) {
            val intent = Intent(context, EarPlaybackService::class.java)
            if (!enabled) {
                context.stopService(intent)
                return
            }
            if (runningFlag.get()) {
                return
            }
            intent.putExtra(EXTRA_STARTED_AS_FOREGROUND, true)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (failure: RuntimeException) {
                Timber.w(failure, "event=ear_service_start_denied")
            }
        }
    }
}
