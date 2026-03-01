package dev.ian.noticlaw.domain

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.ian.noticlaw.service.NotiGatewayService

/**
 * Executes actions derived from LLM analysis.
 * Receives a reference to the gateway service to cancel original notifications,
 * and uses NotificationManager to post overridden (reNotify) alerts.
 */
class ActionEngine(
    private val context: Context,
    private val gateway: NotiGatewayService
) {
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createHighPriorityChannel()
    }

    private fun createHighPriorityChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = CHANNEL_ID_HIGH_PRIORITY
            val channelName = "NotiClaw Important Alerts"
            val channelDesc = "High signal notifications surfaced by NotiClaw"
            
            val channel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_HIGH).apply {
                description = channelDesc
                enableVibration(true)
                setShowBadge(true)
                // Bypass DND if the user allows this channel to bypass DND in system settings
                setBypassDnd(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * Removes a notification from the status bar silently.
     */
    fun cancelNotification(key: String) {
        gateway.cancelNotification(key)
    }

    /**
     * Republishes a high-signal notification through NotiClaw's own high-priority channel.
     * Click action: currently directs to the NotiClaw Audit Log (MVP compromise).
     */
    fun reNotify(originalPackage: String, title: String, text: String) {
        val notificationId = System.currentTimeMillis().toInt()

        // MVP: clicking the re-notified alert should open NotiClaw's main screen.
        // We omit the PendingIntent creation here for brevity, letting it just be a static alert.
        val builder = NotificationCompat.Builder(context, CHANNEL_ID_HIGH_PRIORITY)
            .setSmallIcon(android.R.drawable.ic_dialog_info) // Replace with app icon later
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)

        notificationManager.notify(notificationId, builder.build())
    }

    companion object {
        const val CHANNEL_ID_HIGH_PRIORITY = "noticlaw_high_priority"
    }
}
