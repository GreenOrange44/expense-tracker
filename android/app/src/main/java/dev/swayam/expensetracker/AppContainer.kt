package dev.swayam.expensetracker

import android.content.Context
import dev.swayam.expensetracker.data.db.AppDatabase
import dev.swayam.expensetracker.ingestion.IngestionPipeline
import dev.swayam.expensetracker.ingestion.IngestionScheduler
import dev.swayam.expensetracker.parser.BankParsers
import dev.swayam.expensetracker.setup.SetupRepository
import dev.swayam.expensetracker.transactions.TransactionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.Clock
import java.time.ZoneId

/**
 * Manual dependency injection (architecture A3): this file is the map of how the
 * app's objects are wired together. Read it top to bottom to see what depends on what.
 *
 * `by lazy` = build the object the first time someone asks for it, then reuse it.
 * Opening the database is slow, so it only happens when something actually needs it.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /** All "now" comes from here. Tests can pass a fixed clock instead. */
    val clock: Clock = Clock.systemUTC()

    /** Product principle: store UTC, show IST. */
    val displayZone: ZoneId = ZoneId.of("Asia/Kolkata")

    /**
     * Lives as long as the process. For short work not tied to any screen, like the
     * SmsReceiver's save. SupervisorJob: one failed job doesn't cancel the others.
     */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database: AppDatabase by lazy { AppDatabase.build(appContext) }

    val transactionRepository: TransactionRepository by lazy {
        TransactionRepository(database.transactionDao(), clock, displayZone)
    }

    val setupRepository: SetupRepository by lazy { SetupRepository(database, clock) }

    val ingestionPipeline: IngestionPipeline by lazy {
        IngestionPipeline(database, BankParsers.all, clock)
    }

    val ingestionScheduler = IngestionScheduler(appContext)

    /** Read-only view of raw-event health, for the "needs attention" card. */
    val rawEventDao get() = database.rawEventDao()
}
