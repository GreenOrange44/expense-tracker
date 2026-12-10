package dev.swayam.expensetracker.ingestion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.swayam.expensetracker.ExpenseTrackerApp
import dev.swayam.expensetracker.data.db.RawSource
import java.time.Duration
import java.time.Instant

/**
 * Reads SMS already in the inbox and captures the bank ones. Two uses, one worker:
 *  - first run (permission just granted): nothing stored yet → scan the last 365 days
 *    (product §5 "Backfill": history from day one);
 *  - catch-up (every app start): scan from 1 day before the newest SMS we already have.
 *    That covers any gap, e.g. SMS that arrived while the app was force-stopped, when
 *    Android delivers it no broadcasts at all (learn/02 §9).
 * Safe to run any number of times: capture() skips messages already stored (same fingerprint).
 */
class SmsBackfillWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED
        ) return Result.failure()

        val container = (applicationContext as ExpenseTrackerApp).container
        val pipeline = container.ingestionPipeline
        val since = scanFrom(container.rawEventDao.latestReceivedAt(RawSource.SMS), Instant.now()).toEpochMilli()

        // The SMS inbox is exposed by the OS as a ContentProvider: a database that belongs
        // to another app (the SMS app), which we query through a URI, with permission.
        val cursor = applicationContext.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(since.toString()),
            "${Telephony.Sms.DATE} ASC",
        ) ?: return Result.retry()

        var stored = 0
        cursor.use {
            while (it.moveToNext()) {
                val origin = it.getString(0) ?: continue
                val body = it.getString(1) ?: continue
                val date = Instant.ofEpochMilli(it.getLong(2))
                if (pipeline.capture(RawSource.SMS, origin, body, date)) stored++
            }
        }
        if (stored > 0) IngestionWorker.enqueue(applicationContext)
        return Result.success()
    }

    companion object {
        private val MAX_HISTORY = Duration.ofDays(365)

        /**
         * Overlap with what we already have. The stored time is the SMS's own timestamp
         * (carrier's clock); the inbox filters on the phone's clock. A day of overlap
         * absorbs any difference, and re-captured messages are dropped by fingerprint.
         */
        private val OVERLAP = Duration.ofDays(1)

        /** Pure function, so the rule is easy to reason about (and to unit-test). */
        fun scanFrom(latestStoredMillis: Long?, now: Instant): Instant {
            val oldest = now.minus(MAX_HISTORY)
            val resume = latestStoredMillis?.let { Instant.ofEpochMilli(it).minus(OVERLAP) } ?: return oldest
            return maxOf(resume, oldest)
        }

        /**
         * One unique name for both uses, different policies:
         *  - REPLACE for "permission just granted": cancel any queued catch-up (it may have
         *    been queued before the grant, and would find no permission) and scan properly.
         *  - KEEP for the routine catch-up: if a scan is already queued or running, that's enough.
         */
        fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "sms-backfill", policy, OneTimeWorkRequestBuilder<SmsBackfillWorker>().build(),
            )
        }
    }
}
