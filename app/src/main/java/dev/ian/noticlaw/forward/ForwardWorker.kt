package dev.ian.noticlaw.forward

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import dev.ian.noticlaw.NotiClawApp
import dev.ian.noticlaw.R
import dev.ian.noticlaw.privacy.DataEgressPolicy
import dev.ian.noticlaw.privacy.DataEgressRequest
import dev.ian.noticlaw.privacy.DataEgressTarget
import timber.log.Timber

class ForwardWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as NotiClawApp
        val work = ForwardWorkData.decode(inputData) ?: return Result.failure()
        val recorder = app.forwardAuditRecorder
        val queue = app.forwardQueue
        val queued = if (work.queueId > 0) queue.get(work.queueId) else null
        if (queued?.state == ForwardQueueState.SENT || queued?.state == ForwardQueueState.DROPPED) {
            return Result.success()
        }
        // The queue row is authoritative when it still holds the text (e.g. a manual retry).
        val message = queued?.message?.takeIf { it.body.isNotBlank() } ?: work.message
        val config = app.forwardConfigStore.config.value

        // Re-checked at send time: the user may have switched forwarding off
        // while the work was waiting for a network.
        val allowed = DataEgressPolicy(forwardAllowed = config.egressAllowed).isAllowed(
            DataEgressRequest(
                target = DataEgressTarget.FORWARD,
                containsNotificationContent = true,
                userInitiated = false
            )
        )
        if (!allowed) {
            recorder.record(work.auditId, work.target, ForwardStatus.SKIPPED, "forwarding disabled")
            if (work.queueId > 0) queue.markDropped(work.queueId, "forwarding disabled")
            return Result.failure()
        }
        val rule = config.rule
        if (rule.onlyWhenLockedOrScreenOff && !work.highPriority) {
            val device = app.deviceStateChecker
            val engaged = device.userEngagedSince(
                postedAt = message.timestamp,
                notificationKey = message.notificationKey
            )
            if (engaged || !device.isAway(rule.minAwayMillis)) {
                Timber.i("event=forward_skipped_in_use target=%s engaged=%s", work.target, engaged)
                recorder.record(work.auditId, work.target, ForwardStatus.SKIPPED, SKIPPED_IN_USE)
                if (work.queueId > 0) queue.markDropped(work.queueId, SKIPPED_IN_USE)
                return Result.failure()
            }
        }
        val target = config.targetFor(work.target)
        if (target == null) {
            recorder.record(work.auditId, work.target, ForwardStatus.FAILED, "not configured")
            if (work.queueId > 0) queue.markFailed(work.queueId, "not configured")
            return Result.failure()
        }

        return when (val result = app.forwardSender.send(target.buildRequest(message))) {
            ForwardSendResult.Success -> {
                Timber.i("event=forward_sent target=%s attempt=%d", work.target, runAttemptCount)
                recorder.record(work.auditId, work.target, ForwardStatus.SUCCESS)
                if (work.queueId > 0) queue.markSent(work.queueId)
                Result.success()
            }
            is ForwardSendResult.Permanent -> {
                Timber.w("event=forward_failed target=%s reason=%s", work.target, result.reason)
                recorder.record(work.auditId, work.target, ForwardStatus.FAILED, result.reason)
                if (work.queueId > 0) queue.markFailed(work.queueId, result.reason)
                Result.failure()
            }
            is ForwardSendResult.Retryable -> onRetryable(work, result.reason)
        }
    }

    private suspend fun onRetryable(work: ForwardWork, reason: String): Result {
        val app = applicationContext as NotiClawApp
        val recorder = app.forwardAuditRecorder
        if (work.queueId <= 0) {
            // Work enqueued before the local queue existed keeps the old fixed limit.
            return if (runAttemptCount + 1 >= MAX_ATTEMPTS) {
                recorder.record(work.auditId, work.target, ForwardStatus.FAILED, reason)
                Result.failure()
            } else {
                recorder.record(work.auditId, work.target, ForwardStatus.RETRYING, reason)
                Result.retry()
            }
        }
        return when (val decision = app.forwardQueue.onRetryableFailure(work.queueId, runAttemptCount + 1, reason)) {
            RetryDecision.RetrySoon -> {
                Timber.i("event=forward_retry target=%s reason=%s", work.target, reason)
                recorder.record(work.auditId, work.target, ForwardStatus.RETRYING, reason)
                Result.retry()
            }
            is RetryDecision.Parked -> {
                Timber.i("event=forward_parked target=%s reason=%s", work.target, reason)
                recorder.record(work.auditId, work.target, ForwardStatus.RETRYING, "$reason, $QUEUED")
                Result.failure()
            }
            is RetryDecision.GaveUp -> {
                Timber.w("event=forward_gave_up target=%s reason=%s", work.target, reason)
                recorder.record(work.auditId, work.target, ForwardStatus.FAILED, reason)
                Result.failure()
            }
        }
    }

    /** Only used when expedited work runs as a foreground service (Android 11 and lower). */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    applicationContext.getString(R.string.forward_worker_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(applicationContext.getString(R.string.forward_worker_notification_title))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return ForegroundInfo(FOREGROUND_ID, notification)
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val SKIPPED_IN_USE = "phone in use"
        const val QUEUED = "queued for later retry"
        private const val CHANNEL_ID = "noticlaw_forwarding"
        private const val FOREGROUND_ID = 4201
    }
}
