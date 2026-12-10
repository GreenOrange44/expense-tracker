package dev.swayam.expensetracker.ingestion

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.swayam.expensetracker.ExpenseTrackerApp

/**
 * Processes pending raw events in the background. WorkManager guarantees it runs
 * eventually, even if the app process is killed right after an SMS arrives, or the
 * phone reboots (architecture §2.3).
 */
class IngestionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as ExpenseTrackerApp).container
        container.ingestionPipeline.processPending()
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "ingestion"

        /**
         * APPEND_OR_REPLACE: if a run is already in progress, queue one more run after it.
         * With KEEP, an SMS arriving mid-run could be missed: the running worker may have
         * already fetched its batch, and no new run would be scheduled.
         */
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<IngestionWorker>().build(),
            )
        }
    }
}
