package dev.ian.noticlaw.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.ear.EarPlaybackService
import dev.ian.noticlaw.ui.utils.PermissionUtils
import timber.log.Timber
import java.util.concurrent.TimeUnit

/**
 * Coordinates automatic process revival and service repair after crashes or OEM kills
 * so NotiClaw does not stay dead until the user manually reopens the app:
 * 1. Synchronous [AlarmManager.setAndAllowWhileIdle] inside the uncaught-exception handler
 *    (persisted in `system_server` before process termination, with crash-storm backoff,
 *    requiring zero extra dangerous permissions).
 * 2. Periodic 15-minute WorkManager watchdog ([ServiceRecoveryWorker]) that also catches
 *    native SIGSEGV/LMK/OriginOS kills where Java exception handlers never execute.
 * 3. Listener rebind escalation ([ListenerHealth.requestRebind] -> [ListenerHealth.forceRebind])
 *    plus [KeepAliveService] and [EarPlaybackService] restoration.
 */
object ServiceRecoveryCoordinator {
    const val ACTION_POST_CRASH_RECOVERY = "dev.ian.noticlaw.service.POST_CRASH_RECOVERY"
    private const val PREFS_NAME = "crash_recovery"
    private const val KEY_CRASH_TIMESTAMPS = "crash_timestamps"
    private const val ALARM_REQUEST_CODE = 4201
    private const val WATCHDOG_WORK_NAME = "noticlaw_service_recovery_watchdog"
    private const val WATCHDOG_INTERVAL_MINUTES = 15L

    /**
     * Called synchronously from [Thread.UncaughtExceptionHandler] right before process death.
     * Uses synchronous SharedPreferences commit + inexact AlarmManager IPC so the wakeup
     * survives immediate termination. Never throws.
     */
    fun schedulePostCrashRecovery(context: Context, now: Long = System.currentTimeMillis()) {
        runCatching {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val prior = parseTimestamps(prefs.getString(KEY_CRASH_TIMESTAMPS, null))
            val (decision, updated) = CrashRecoveryPolicy.decideAfterCrash(prior, now)
            // Synchronous commit so crash history survives immediate process exit.
            prefs.edit()
                .putString(KEY_CRASH_TIMESTAMPS, updated.joinToString(","))
                .commit()

            if (!decision.shouldScheduleImmediate) {
                Timber.w(
                    "event=crash_recovery_throttled recentCrashes=%d",
                    decision.recentCrashCount
                )
                return
            }

            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            val intent = Intent(appContext, RecoveryReceiver::class.java)
                .setAction(ACTION_POST_CRASH_RECOVERY)
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAtElapsed = SystemClock.elapsedRealtime() + decision.delayMillis
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent
                )
            } else {
                alarmManager.set(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAtElapsed,
                    pendingIntent
                )
            }
            Timber.i(
                "event=crash_recovery_scheduled delayMs=%d recentCrashes=%d",
                decision.delayMillis,
                decision.recentCrashCount
            )
        }.onFailure { failure ->
            Timber.w(failure, "event=crash_recovery_schedule_failed")
        }
    }

    /**
     * Ensures the 15-minute WorkManager watchdog is scheduled whenever any background
     * NotiClaw capability is active. Idempotent and never throws.
     */
    fun ensureWatchdogScheduled(context: Context) {
        runCatching {
            val app = context.applicationContext as NotiClawApp
            val shouldWatch = PermissionUtils.isNotificationListenerEnabled(app) ||
                app.reliabilityConfigStore.config.value.keepAliveEnabled ||
                app.earConfigStore.config.value.enabled ||
                app.forwardConfigStore.config.value.egressAllowed
            val workManager = WorkManager.getInstance(app)
            if (!shouldWatch) {
                workManager.cancelUniqueWork(WATCHDOG_WORK_NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<ServiceRecoveryWorker>(
                WATCHDOG_INTERVAL_MINUTES,
                TimeUnit.MINUTES
            ).build()
            workManager.enqueueUniquePeriodicWork(
                WATCHDOG_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }.onFailure { failure ->
            Timber.w(failure, "event=recovery_watchdog_schedule_failed")
        }
    }

    /**
     * Repairs notification listener binding, keep-alive foreground service, ear playback
     * foreground service, and queued forward work. Safe to invoke from receiver, worker,
     * boot restore, or startup grace check.
     */
    fun recover(context: Context, trigger: String) {
        val app = context.applicationContext as NotiClawApp
        val permissionGranted = PermissionUtils.isNotificationListenerEnabled(app)
        val now = System.currentTimeMillis()
        val repairAction = CrashRecoveryPolicy.decideListenerRepair(
            permissionGranted = permissionGranted,
            state = ListenerHealth.state.value,
            now = now
        )
        when (repairAction) {
            ListenerRepairAction.REQUEST_REBIND -> ListenerHealth.requestRebind(app, now)
            ListenerRepairAction.FORCE_REBIND -> ListenerHealth.forceRebind(app)
            ListenerRepairAction.NONE -> Unit
        }

        val keepAliveEnabled = app.reliabilityConfigStore.config.value.keepAliveEnabled
        val earEnabled = app.earConfigStore.config.value.enabled
        val forwardingEnabled = app.forwardConfigStore.config.value.egressAllowed

        runCatching { KeepAliveService.sync(app, keepAliveEnabled) }
        runCatching { EarPlaybackService.sync(app, earEnabled) }
        if (forwardingEnabled) {
            runCatching {
                app.forwardScheduler.ensureRecoveryScheduled()
                app.forwardScheduler.recoverNow()
            }
        }
        ensureWatchdogScheduled(app)

        Timber.i(
            "event=service_recovery_ran trigger=%s listenerPerm=%s listenerConn=%s repair=%s keepAlive=%s earEnabled=%s earServiceRunning=%s",
            trigger,
            permissionGranted,
            ListenerHealth.state.value.connected,
            repairAction,
            keepAliveEnabled,
            earEnabled,
            EarPlaybackService.isRunning
        )
    }

    private fun parseTimestamps(raw: String?): List<Long> =
        raw.orEmpty()
            .split(',')
            .mapNotNull { it.trim().toLongOrNull() }
}
