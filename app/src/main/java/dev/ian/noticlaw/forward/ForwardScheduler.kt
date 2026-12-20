package dev.ian.noticlaw.forward

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

interface ForwardScheduler {
    /** Returns false when the same message is already queued for, or was just sent to, [target]. */
    suspend fun enqueue(
        message: ForwardMessage,
        target: ForwardTargetType,
        auditId: Long,
        delayMillis: Long = 0L,
        highPriority: Boolean = false
    ): Boolean
}

/**
 * Writes each target to the local [ForwardRetryQueue] first, then schedules one
 * WorkManager request per queue row. Unique work names use the row id with KEEP,
 * so recovery can re-schedule every pending row without creating duplicates.
 */
class WorkManagerForwardScheduler(
    context: Context,
    private val queue: ForwardRetryQueue,
    private val clock: () -> Long = System::currentTimeMillis
) : ForwardScheduler {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override suspend fun enqueue(
        message: ForwardMessage,
        target: ForwardTargetType,
        auditId: Long,
        delayMillis: Long,
        highPriority: Boolean
    ): Boolean {
        val item = queue.offer(message, target, auditId, delayMillis, highPriority) ?: return false
        schedule(item)
        return true
    }

    fun schedule(item: ForwardQueueItem) {
        val delay = (item.nextAttemptAt - clock()).coerceAtLeast(0L)
        val builder = OneTimeWorkRequestBuilder<ForwardWorker>()
            .setInputData(
                ForwardWorkData.encode(item.message, item.target, item.auditId, item.id, item.highPriority)
            )
            .setConstraints(networkConstraint())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .addTag(TAG_FORWARD)
        if (delay > 0L) {
            builder.setInitialDelay(delay, TimeUnit.MILLISECONDS)
        } else if (item.highPriority) {
            // Expedited work cannot be delayed; it runs ahead of app standby buckets.
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        workManager.enqueueUniqueWork(uniqueName(item.id), ExistingWorkPolicy.KEEP, builder.build())
    }

    /** Periodic sweep that revives parked and orphaned rows; survives reboots via WorkManager. */
    fun ensureRecoveryScheduled() {
        val request = PeriodicWorkRequestBuilder<ForwardQueueRecoveryWorker>(
            RECOVERY_INTERVAL_MINUTES,
            TimeUnit.MINUTES
        ).setConstraints(networkConstraint()).build()
        workManager.enqueueUniquePeriodicWork(
            RECOVERY_PERIODIC_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun recoverNow() {
        val request = OneTimeWorkRequestBuilder<ForwardQueueRecoveryWorker>().build()
        workManager.enqueueUniqueWork(RECOVERY_ONCE_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    private fun networkConstraint() =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val TAG_FORWARD = "forward"
        private const val BACKOFF_SECONDS = 30L
        private const val RECOVERY_INTERVAL_MINUTES = 15L
        private const val RECOVERY_PERIODIC_NAME = "forward-queue-recovery"
        private const val RECOVERY_ONCE_NAME = "forward-queue-recovery-once"

        fun uniqueName(queueId: Long) = "forward-q-$queueId"
    }
}
