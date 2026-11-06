package dev.ian.noticlaw.forward

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

interface ForwardScheduler {
    fun enqueue(message: ForwardMessage, target: ForwardTargetType, auditId: Long, delayMillis: Long = 0L)
}

/**
 * One work request per target so a retry never re-sends to a target that already
 * succeeded. The message text sits in WorkManager's input data until the work is
 * pruned, which is why it is capped to fit the 10 KB data limit.
 */
class WorkManagerForwardScheduler(context: Context) : ForwardScheduler {
    private val workManager = WorkManager.getInstance(context.applicationContext)

    override fun enqueue(
        message: ForwardMessage,
        target: ForwardTargetType,
        auditId: Long,
        delayMillis: Long
    ) {
        val request = OneTimeWorkRequestBuilder<ForwardWorker>()
            .setInputData(ForwardWorkData.encode(message, target, auditId))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .setInitialDelay(delayMillis.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(
            "forward-${message.contentHash}-${target.name}",
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    private companion object {
        const val BACKOFF_SECONDS = 30L
    }
}
