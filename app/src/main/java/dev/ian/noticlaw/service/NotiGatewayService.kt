package dev.ian.noticlaw.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.domain.action.ActionEngine
import dev.ian.noticlaw.domain.action.NotificationCanceller
import dev.ian.noticlaw.domain.notification.NotificationExtractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

class NotiGatewayService : NotificationListenerService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var extractor: NotificationExtractor
    private lateinit var processor: NotificationProcessor

    override fun onCreate() {
        super.onCreate()
        val app = application as NotiClawApp
        extractor = NotificationExtractor(this)
        processor = NotificationProcessor(
            database = app.database,
            ruleProvider = app.ruleProvider,
            decisionPipeline = app.decisionPipeline,
            actionExecutor = ActionEngine(
                context = this,
                canceller = NotificationCanceller { key -> cancelNotification(key) }
            )
        )
        Timber.d("Notification listener created")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Timber.d("Notification listener connected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) {
            return
        }

        val notification = runCatching {
            extractor.extract(sbn)
        }.onFailure {
            Timber.w(it, "Notification extraction failed; source notification was kept")
        }.getOrNull() ?: return

        serviceScope.launch {
            runCatching {
                processor.process(notification)
            }.onFailure {
                Timber.e(it, "Notification processing failed; source notification was kept")
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        Timber.d("Notification listener destroyed")
        super.onDestroy()
    }
}
