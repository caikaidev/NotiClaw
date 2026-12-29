package dev.ian.noticlaw.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import timber.log.Timber

/**
 * Non-exported receiver triggered by [ServiceRecoveryCoordinator]'s post-crash wakeup alarm
 * to revive the process, rebind [NotiGatewayService], and restore foreground services.
 */
class RecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ServiceRecoveryCoordinator.ACTION_POST_CRASH_RECOVERY) return
        Timber.i("event=post_crash_recovery_receiver_triggered")
        ServiceRecoveryCoordinator.recover(
            context = context,
            trigger = "post_crash_alarm"
        )
    }
}
