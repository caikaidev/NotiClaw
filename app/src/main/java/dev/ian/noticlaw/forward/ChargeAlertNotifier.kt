package dev.ian.noticlaw.forward

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.ian.noticlaw.R
import dev.ian.noticlaw.domain.message.ChargeAlert
import dev.ian.noticlaw.domain.message.ChargeKind
import dev.ian.noticlaw.domain.message.ChargeRules
import dev.ian.noticlaw.domain.message.ChargeSmsDetector
import dev.ian.noticlaw.domain.notification.NormalizedNotification
import timber.log.Timber

/**
 * Posts a heads-up notification on this phone when a charge notice arrives, so a
 * debit is noticed even with forwarding off. Purely local: nothing leaves the device.
 */
class ChargeAlertNotifier(
    private val context: Context,
    private val rulesProvider: () -> ChargeRules,
    private val deduplicator: ForwardDeduplicator = ForwardDeduplicator()
) {
    private val manager = NotificationManagerCompat.from(context)

    fun maybeNotify(notification: NormalizedNotification): ChargeAlert? {
        val rules = rulesProvider()
        if (!rules.enabled || !rules.localAlert) return null
        val message = ForwardMessage.from(notification)
        if (message.body.isBlank()) return null
        val alert = ChargeSmsDetector.detect(message.body, message.sender, rules) ?: return null
        if (!deduplicator.tryAcquire(notification.key, message.contentHash, message.body)) return null
        post(alert, message)
        return alert
    }

    private fun post(alert: ChargeAlert, message: ForwardMessage) {
        if (!manager.areNotificationsEnabled()) {
            Timber.i("event=charge_alert_suppressed reason=notifications_disabled")
            return
        }
        ensureChannel()
        val detail = listOfNotNull(alert.amount?.let { "¥$it" }, alert.merchant).joinToString(" · ")
        val title = if (detail.isEmpty()) {
            context.getString(kindLabel(alert.kind))
        } else {
            context.getString(R.string.charge_alert_title_format, context.getString(kindLabel(alert.kind)), detail)
        }
        val launch = context.packageManager.getLaunchIntentForPackage(message.packageName)
            ?: context.packageManager.getLaunchIntentForPackage(context.packageName)
        val contentIntent = launch?.let {
            PendingIntent.getActivity(
                context,
                message.contentHash.hashCode(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val built = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(message.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message.body))
            .setSubText(message.appName ?: message.sender)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setColor(ALERT_COLOR)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        runCatching { manager.notify(message.contentHash.hashCode(), built) }
            .onFailure { Timber.w(it, "event=charge_alert_failed") }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.charge_alert_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.charge_alert_channel_desc)
                enableVibration(true)
                setShowBadge(true)
            }
        )
    }

    companion object {
        const val CHANNEL_ID = "noticlaw_charge_alert"
        private const val ALERT_COLOR = 0xFFD32F2F.toInt()

        fun kindLabel(kind: ChargeKind): Int = when (kind) {
            ChargeKind.DEDUCTION -> R.string.charge_kind_deduction
            ChargeKind.AUTO_RENEWAL -> R.string.charge_kind_auto_renewal
            ChargeKind.AUTO_DEBIT -> R.string.charge_kind_auto_debit
            ChargeKind.UPCOMING -> R.string.charge_kind_upcoming
            ChargeKind.FAILED -> R.string.charge_kind_failed
            ChargeKind.ONGOING -> R.string.charge_kind_ongoing
        }
    }
}
