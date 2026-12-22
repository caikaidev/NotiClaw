package dev.ian.noticlaw.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Periodic background health watchdog that revives NotiClaw after native crashes,
 * LMK kills, or OriginOS background stops, repairing the NotificationListenerService
 * binding and configured foreground services without requiring the user to open the app.
 */
class ServiceRecoveryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        ServiceRecoveryCoordinator.recover(
            context = applicationContext,
            trigger = "periodic_watchdog"
        )
        return Result.success()
    }
}
