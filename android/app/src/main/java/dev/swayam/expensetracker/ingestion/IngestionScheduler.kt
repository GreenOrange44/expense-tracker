package dev.swayam.expensetracker.ingestion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy

/**
 * A small wrapper so ViewModels can say "process soon" without holding a Context
 * (a ViewModel outlives Activities, so keeping an Activity Context in one leaks it).
 */
class IngestionScheduler(private val appContext: Context) {
    fun processSoon() = IngestionWorker.enqueue(appContext)

    /** Permission was just granted: scan the inbox now (365 days on first run). */
    fun backfillInbox() = SmsBackfillWorker.enqueue(appContext, ExistingWorkPolicy.REPLACE)

    /** Called on every process start: pick up any SMS the receiver missed. No-op without permission. */
    fun catchUpInbox() {
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_SMS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) SmsBackfillWorker.enqueue(appContext, ExistingWorkPolicy.KEEP)
    }
}
