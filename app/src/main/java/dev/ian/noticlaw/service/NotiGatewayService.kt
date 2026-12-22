package dev.ian.noticlaw.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.domain.action.NotificationCanceller
import dev.ian.noticlaw.domain.notification.NotificationExtractor
import dev.ian.noticlaw.ear.EarStageOutcome
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import timber.log.Timber

class NotiGatewayService : NotificationListenerService() {
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Timber.e(throwable, "event=listener_coroutine_error")
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private lateinit var extractor: NotificationExtractor
    private lateinit var processor: NotificationProcessor

    /**
     * Latest pending processing job per notification key. Apps like Telegram repost
     * the same summary notification several times per second; only the newest update
     * is worth a full pipeline run, so a superseded job is cancelled before it can
     * claim a slot in the inference queue.
     */
    private val pendingJobs = ConcurrentHashMap<String, Job>()

    override fun onCreate() {
        super.onCreate()
        val app = application as NotiClawApp
        extractor = NotificationExtractor(this)
        processor = app.createNotificationProcessor(
            NotificationCanceller { key -> cancelNotification(key) }
        )
        Timber.i("event=listener_created")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        ListenerHealth.onConnected()
        Timber.i("event=listener_connected")
        val app = application as NotiClawApp
        app.restoreBackgroundWork()
        app.warmUpLocalModel(reason = "listener_connected")
    }

    override fun onListenerDisconnected() {
        Timber.w("event=listener_disconnected")
        ListenerHealth.onDisconnected()
        super.onListenerDisconnected()
        // OEM battery managers sometimes drop the binding while the permission stays granted.
        ListenerHealth.requestRebind(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        ListenerHealth.onEvent()
        if (sbn.packageName == packageName) {
            Timber.d("event=notification_skipped reason=self package=%s key=%s", sbn.packageName, sbn.key)
            return
        }
        if (sbn.isOngoing) {
            Timber.d("event=notification_skipped reason=ongoing package=%s key=%s", sbn.packageName, sbn.key)
            return
        }
        val app = application as NotiClawApp
        val isMonitored = app.ruleRepository.isMonitored(sbn.packageName)
        val smsSource = !isMonitored && app.shouldProcessAsSmsSource(sbn.packageName)
        if (smsSource) {
            Timber.i("event=notification_accepted reason=sms_source package=%s key=%s", sbn.packageName, sbn.key)
        }
        val collectCorpusOnly = !isMonitored && !smsSource && app.corpusRepository.shouldCollectFromUnmonitored()
        val earOnly = !isMonitored && !smsSource && app.shouldBriefUnmonitored(sbn.packageName)
        if (!isMonitored && !smsSource && !collectCorpusOnly && !earOnly) {
            Timber.d(
                "event=notification_skipped reason=unmonitored package=%s key=%s",
                sbn.packageName,
                sbn.key
            )
            app.traceEarArrival(sbn.packageName, sbn.key, EarStageOutcome.SKIP, "unmonitored_package")
            return
        }

        val notification = runCatching {
            extractor.extract(sbn)
        }.onFailure {
            Timber.e(
                it,
                "event=notification_extraction_failed package=%s key=%s postedAt=%d",
                sbn.packageName,
                sbn.key,
                sbn.postTime
            )
        }.getOrNull() ?: return

        val isGroupSummary = (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        if (isGroupSummary && !notification.observation.textAvailable) {
            app.traceEarArrival(sbn.packageName, sbn.key, EarStageOutcome.SKIP, "empty_group_summary")
            Timber.d(
                "event=notification_skipped reason=empty_group_summary package=%s key=%s obs=%s",
                sbn.packageName,
                sbn.key,
                notification.observation.status
            )
            return
        }

        if (earOnly) {
            serviceScope.launch {
                runCatching { app.submitEarOnly(notification) }
                    .onFailure {
                        Timber.w(it, "event=ear_only_submit_failed package=%s key=%s", sbn.packageName, sbn.key)
                    }
            }
        }

        if (collectCorpusOnly || earOnly) {
            if (!collectCorpusOnly) return
            Timber.d(
                "event=notification_skipped reason=unmonitored corpusOnly=true package=%s key=%s",
                sbn.packageName,
                sbn.key
            )
            serviceScope.launch {
                runCatching {
                    app.corpusRepository.collectFromNotification(
                        notification = notification,
                        isMonitoredApp = false
                    )
                }.onFailure {
                    Timber.w(
                        it,
                        "event=corpus_collect_failed package=%s key=%s",
                        notification.packageName,
                        notification.key
                    )
                }
            }
            return
        }

        app.traceEarArrival(sbn.packageName, sbn.key, EarStageOutcome.PASS, "full_pipeline")
        val job = serviceScope.launch {
            runCatching {
                processor.process(notification)
            }.onFailure {
                Timber.e(
                    it,
                    "event=notification_processing_failed package=%s key=%s postedAt=%d",
                    notification.packageName,
                    notification.key,
                    notification.postedAt
                )
            }
        }
        pendingJobs.put(notification.key, job)?.let { superseded ->
            superseded.cancel()
            Timber.d(
                "event=notification_coalesced package=%s key=%s",
                notification.packageName,
                notification.key
            )
        }
        job.invokeOnCompletion {
            pendingJobs.remove(notification.key, job)
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification,
        rankingMap: RankingMap,
        reason: Int
    ) {
        super.onNotificationRemoved(sbn, rankingMap, reason)
        if (reason == REASON_CLICK || reason == REASON_CANCEL || reason == REASON_CANCEL_ALL) {
            (application as NotiClawApp).deviceActivityTracker.markHandled(sbn.key)
        }
    }

    override fun onDestroy() {
        pendingJobs.clear()
        serviceScope.cancel()
        Timber.i("event=listener_destroyed")
        super.onDestroy()
    }
}
