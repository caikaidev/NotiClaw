package dev.ian.noticlaw.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.ian.noticlaw.NotiClawApp
import timber.log.Timber

/**
 * Restores background work after a reboot or an app update: restarts the optional
 * keep-alive service, repairs the listener binding and re-schedules queued forwards.
 * Not exported; these broadcasts come from the system.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        Timber.i("event=boot_restore action=%s", intent.action)
        (context.applicationContext as NotiClawApp).restoreBackgroundWork()
    }

    private companion object {
        val HANDLED_ACTIONS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
