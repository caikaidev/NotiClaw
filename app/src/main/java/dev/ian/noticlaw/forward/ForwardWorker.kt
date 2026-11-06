package dev.ian.noticlaw.forward

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.ian.noticlaw.NotiClawApp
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
            return Result.failure()
        }
        val rule = config.rule
        if (rule.onlyWhenLockedOrScreenOff) {
            val device = app.deviceStateChecker
            val engaged = device.userEngagedSince(
                postedAt = work.message.timestamp,
                notificationKey = work.message.notificationKey
            )
            if (engaged || !device.isAway(rule.minAwayMillis)) {
                Timber.i("event=forward_skipped_in_use target=%s engaged=%s", work.target, engaged)
                recorder.record(work.auditId, work.target, ForwardStatus.SKIPPED, SKIPPED_IN_USE)
                return Result.failure()
            }
        }
        val target = config.targetFor(work.target)
        if (target == null) {
            recorder.record(work.auditId, work.target, ForwardStatus.FAILED, "not configured")
            return Result.failure()
        }

        return when (val result = app.forwardSender.send(target.buildRequest(work.message))) {
            ForwardSendResult.Success -> {
                Timber.i("event=forward_sent target=%s attempt=%d", work.target, runAttemptCount)
                recorder.record(work.auditId, work.target, ForwardStatus.SUCCESS)
                Result.success()
            }
            is ForwardSendResult.Permanent -> {
                Timber.w("event=forward_failed target=%s reason=%s", work.target, result.reason)
                recorder.record(work.auditId, work.target, ForwardStatus.FAILED, result.reason)
                Result.failure()
            }
            is ForwardSendResult.Retryable -> {
                if (runAttemptCount + 1 >= MAX_ATTEMPTS) {
                    Timber.w("event=forward_gave_up target=%s reason=%s", work.target, result.reason)
                    recorder.record(work.auditId, work.target, ForwardStatus.FAILED, result.reason)
                    Result.failure()
                } else {
                    Timber.i("event=forward_retry target=%s reason=%s", work.target, result.reason)
                    recorder.record(work.auditId, work.target, ForwardStatus.RETRYING, result.reason)
                    Result.retry()
                }
            }
        }
    }

    companion object {
        const val MAX_ATTEMPTS = 5
        const val SKIPPED_IN_USE = "phone in use"
    }
}
