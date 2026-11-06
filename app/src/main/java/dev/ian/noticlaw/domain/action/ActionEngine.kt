package dev.ian.noticlaw.domain.action

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.analyzer.ActionDirective
import dev.ian.noticlaw.domain.analyzer.NotificationDecision
import dev.ian.noticlaw.domain.notification.NormalizedNotification

fun interface NotificationCanceller {
    fun cancel(key: String)
}

interface NotificationActionExecutor {
    fun execute(
        notification: NormalizedNotification,
        decision: NotificationDecision
    ): ActionDirective
}

class ActionEngine(
    private val context: Context,
    private val canceller: NotificationCanceller
) : NotificationActionExecutor {
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createHighPriorityChannel()
    }

    override fun execute(
        notification: NormalizedNotification,
        decision: NotificationDecision
    ): ActionDirective {
        return when (decision.action) {
            ActionDirective.KEEP -> ActionDirective.KEEP
            ActionDirective.RE_NOTIFY -> {
                reNotify(
                    title = notification.displayTitle()
                        ?: notification.appName
                        ?: notification.packageName,
                    text = decision.summary ?: notification.displayContent()
                )
                ActionDirective.RE_NOTIFY
            }
            // The forward itself is queued by the processor once the audit row exists;
            // the source notification is deliberately left in place.
            ActionDirective.FORWARD -> ActionDirective.FORWARD
            ActionDirective.DISMISS -> {
                if (notification.eligibility.mayAutoDismiss) {
                    canceller.cancel(notification.key)
                    ActionDirective.DISMISS
                } else {
                    ActionDirective.KEEP
                }
            }
        }
    }

    private fun createHighPriorityChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID_HIGH_PRIORITY,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                enableVibration(true)
                setShowBadge(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun reNotify(title: String, text: String) {
        val notificationId = System.currentTimeMillis().toInt()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID_HIGH_PRIORITY)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(notificationId, notification)
    }

    companion object {
        const val CHANNEL_ID_HIGH_PRIORITY = "noticlaw_high_priority"
    }
}
