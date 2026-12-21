package dev.ian.noticlaw.forward

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.ian.noticlaw.NotiClawApp
import timber.log.Timber

/**
 * Re-schedules queued forwards whose work is missing or whose retry wait is over,
 * and prunes finished rows. Safe to run any time: scheduling uses KEEP.
 */
class ForwardQueueRecoveryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as NotiClawApp
        val pruned = app.forwardQueue.prune()
        if (!app.forwardConfigStore.config.value.egressAllowed) return Result.success()
        val due = app.forwardQueue.dueForScheduling()
        due.forEach(app.forwardScheduler::schedule)
        Timber.i("event=forward_queue_recovered rescheduled=%d pruned=%d", due.size, pruned)
        return Result.success()
    }
}
