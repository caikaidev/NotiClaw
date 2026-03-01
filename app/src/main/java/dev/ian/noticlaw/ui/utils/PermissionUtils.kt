package dev.ian.noticlaw.ui.utils

import android.content.Context
import androidx.core.app.NotificationManagerCompat

object PermissionUtils {

    /**
     * Checks if the Notification Listener Service permission is granted for our app.
     */
    fun isNotificationListenerEnabled(context: Context): Boolean {
        val enabledListeners = NotificationManagerCompat.getEnabledListenerPackages(context)
        return enabledListeners.contains(context.packageName)
    }
}
