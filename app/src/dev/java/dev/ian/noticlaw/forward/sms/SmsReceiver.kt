package dev.ian.noticlaw.forward.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.domain.action.NotificationCanceller
import dev.ian.noticlaw.forward.SmsNotifications
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Dev-channel supplement to notification capture: sees SMS the system hides from
 * notifications and knows the SIM slot. Inert unless forwarding is enabled.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val app = context.applicationContext as NotiClawApp
        if (!app.forwardConfigStore.config.value.egressAllowed) return

        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            ?.filterNotNull()
            .orEmpty()
        if (parts.isEmpty()) return
        val receivedAt = parts.first().timestampMillis.takeIf { it > 0 }
            ?: System.currentTimeMillis()
        val slot = SimUtils.slotIndex(context, intent)
        // Multipart messages arrive as several PDUs from one sender.
        val messages = parts.groupBy { it.originatingAddress.orEmpty() }
            .mapValues { (_, pdus) -> pdus.joinToString("") { it.messageBody.orEmpty() } }
            .filterValues(String::isNotBlank)

        val pending = goAsync()
        app.applicationScope.launch {
            try {
                val processor = app.createNotificationProcessor(NotificationCanceller { })
                messages.forEach { (sender, body) ->
                    runCatching {
                        processor.process(SmsNotifications.from(sender, body, receivedAt, slot))
                    }.onFailure { Timber.e(it, "event=sms_processing_failed") }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
