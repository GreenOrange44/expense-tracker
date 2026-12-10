package dev.swayam.expensetracker.ingestion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import dev.swayam.expensetracker.ExpenseTrackerApp
import dev.swayam.expensetracker.data.db.RawSource
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * The OS calls onReceive when an SMS arrives, even if the app is closed: it starts
 * our process just for this (Application.onCreate runs first, no UI).
 * Registered in AndroidManifest.xml.
 *
 * We have about 10 seconds. So: save the raw text (fast), schedule the worker, done.
 * All the parsing happens in IngestionWorker.
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return

        // A long SMS arrives as several parts ("multipart"). Join them back into one message.
        val messages = parts.groupBy { it.originatingAddress.orEmpty() }
            .map { (origin, pieces) ->
                Triple(origin, pieces.joinToString("") { it.messageBody.orEmpty() }, pieces.first().timestampMillis)
            }

        val container = (context.applicationContext as ExpenseTrackerApp).container

        // goAsync(): "don't kill me when onReceive returns, I'll call finish() myself".
        // It still has to finish within the ~10 s limit, but now it can do database work
        // off the main thread.
        val pending = goAsync()
        container.appScope.launch {
            try {
                var stored = false
                for ((origin, body, timestamp) in messages) {
                    stored = container.ingestionPipeline
                        .capture(RawSource.SMS, origin, body, Instant.ofEpochMilli(timestamp)) || stored
                }
                if (stored) IngestionWorker.enqueue(context)
            } finally {
                pending.finish()
            }
        }
    }
}
