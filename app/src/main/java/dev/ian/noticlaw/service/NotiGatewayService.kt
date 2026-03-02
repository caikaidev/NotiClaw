package dev.ian.noticlaw.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import android.util.Log
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.data.local.AuditLogEntity
import dev.ian.noticlaw.data.local.RawNotificationEntity
import dev.ian.noticlaw.domain.ActionEngine
import dev.ian.noticlaw.domain.NotificationData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber

class NotiGatewayService : NotificationListenerService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var actionEngine: ActionEngine

    override fun onCreate() {
        super.onCreate()
        actionEngine = ActionEngine(this, this)
        Timber.d("NotiGatewayService created")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Timber.d("NotiGatewayService connected to system")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // Skip our own re-notified alerts or ongoing system foreground services
        if (sbn.packageName == packageName || sbn.isOngoing) {
            return
        }

        val extras = sbn.notification.extras
        
        // 1. Core properties
        val title = extras.getString(Notification.EXTRA_TITLE) ?: ""
        val titleBig = extras.getString(Notification.EXTRA_TITLE_BIG) ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
        val summaryText = extras.getString(Notification.EXTRA_SUMMARY_TEXT) ?: ""
        val infoText = extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString() ?: ""
        val tickerText = sbn.notification.tickerText?.toString() ?: ""

        // 2. Arrays (InboxStyle & MessagingStyle)
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.joinToString("\n") { "• $it" } ?: ""
            
        // For MessagingStyle (e.g., Telegram, SMS)
        // Extract the full historical messages list using the official Notification.MessagingStyle API
        var messagesLog = ""
        val messagingStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(sbn.notification)
        if (messagingStyle != null && messagingStyle.messages.isNotEmpty()) {
            val sb = java.lang.StringBuilder()
            for (msg in messagingStyle.messages) {
                val senderName = msg.person?.name ?: "User"
                sb.append("[$senderName]: ${msg.text}\n")
            }
            messagesLog = sb.toString().trim()
        }

        // 3. Fallback View Text Extraction? (Skipped for performance unless deeply required. 
        // We rely on the vast extras for now as 99% of apps populate them.)
        
        val finalTitle = titleBig.takeIf { it.isNotBlank() } ?: title
        
        // Compile all extracted data into a single comprehensive structure for the raw DB block
        val contentBuilder = StringBuilder().apply {
            if (finalTitle.isNotBlank()) append("■ Title: $finalTitle\n")
            if (subText.isNotBlank()) append("■ SubText: $subText\n")
            if (summaryText.isNotBlank()) append("■ Summary: $summaryText\n")
            
            val mainBody = listOf(bigText, text, textLines, tickerText, infoText).firstOrNull { it.isNotBlank() }
            if (!mainBody.isNullOrBlank()) append("■ Body: $mainBody\n")
            
            if (messagesLog.isNotBlank()) append("■ Messages: $messagesLog\n")
        }
        val aggregatedContent = contentBuilder.toString().trim()

        // Filter truly empty notifications
        if (aggregatedContent.isBlank()) {
            return
        }

        // Domain object for future LLM Action
        val notificationData = NotificationData(
            key = sbn.key,
            packageName = sbn.packageName,
            title = finalTitle,
            text = aggregatedContent,
            timestamp = sbn.postTime
        )

        // EXHAUSTIVE LOGGING SUPPLEMENT: Dump the ENTIRE extras bundle to ensure we don't miss anything in our field test
        val rawExtrasDump = StringBuilder("\n--- FULL EXTRAS DUMP ---\n")
        extras.keySet().forEach { k ->
            val v = extras.get(k)
            val type = v?.javaClass?.simpleName ?: "null"
            val valueStr = if (v is Array<*> || v is IntArray || v is LongArray) {
                "[Array Data]"
            } else {
                v.toString().take(200) // Truncate extremely long raw values to keep logs readable
            }
            rawExtrasDump.append("[$k] ($type): $valueStr\n")
        }
        rawExtrasDump.append("------------------------")

        val logMessage = ">> NEW NOTIFICATION from [${notificationData.packageName}]\n$aggregatedContent\n$rawExtrasDump"
        Timber.i(logMessage)

        val db = (application as NotiClawApp).database
        serviceScope.launch {
            // Write to the RAW grouping table
            val appName = try {
                val pm = packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (e: Exception) {
                null
            }
            
            db.rawNotificationDao().insert(
                RawNotificationEntity(
                    packageName = notificationData.packageName,
                    appName = appName,
                    title = finalTitle.ifBlank { null },
                    content = aggregatedContent,
                    timestamp = notificationData.timestamp
                )
            )

            // Temporary MVP Logic: Also populate AuditLog to keep MVP Phase 2 UI working
            db.auditLogDao().insert(
                AuditLogEntity(
                    packageName = notificationData.packageName,
                    title = finalTitle,
                    text = aggregatedContent,
                    verdict = "Logged locally",
                    timestamp = notificationData.timestamp
                )
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // We do not care about user-dismissed notifications at this stage.
    }

    override fun onDestroy() {
        super.onDestroy()
        Timber.d("NotiGatewayService destroyed")
    }

    companion object {
        private const val TAG = "NotiGatewayService"
    }
}
