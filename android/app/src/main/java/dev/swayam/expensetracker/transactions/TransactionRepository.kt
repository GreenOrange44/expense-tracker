package dev.swayam.expensetracker.transactions

import dev.swayam.expensetracker.core.Ids
import dev.swayam.expensetracker.data.db.CategorySource
import dev.swayam.expensetracker.data.db.ReviewState
import dev.swayam.expensetracker.data.db.SyncState
import dev.swayam.expensetracker.data.db.TransactionDao
import dev.swayam.expensetracker.data.db.TransactionEntity
import dev.swayam.expensetracker.data.db.TransactionKind
import dev.swayam.expensetracker.data.db.TransactionListRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** What the user typed in, already validated. The amount is always positive here. */
data class ManualEntry(
    val amountPaise: Long,
    val kind: TransactionKind, // EXPENSE or INCOME
    val accountId: String,
    val categoryId: String?,
    val note: String?,
    val occurredAt: Instant? = null, // null = now
)

/**
 * The only way the rest of the app reads or writes transactions. ViewModels never
 * touch the DAO directly, so rules like "expenses are stored as negative numbers"
 * live in exactly one place.
 */
class TransactionRepository(
    private val dao: TransactionDao,
    private val clock: Clock,
    private val zone: ZoneId,
) {
    fun observeRecent(): Flow<List<TransactionListRow>> = dao.observeRecent(limit = 500)

    /**
     * Spending in the current calendar month, with month boundaries in IST (schema §5.1).
     *
     * The month is itself a Flow, not a value read once. Before, the month was computed when
     * this function was called, and the list screen's ViewModel lives as long as the app,
     * so after midnight on the 1st it kept showing last month's total (test run ISS-04).
     * Now: whenever the month changes, flatMapLatest drops the old query and starts one for
     * the new month.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSpentThisMonth(): Flow<Long> =
        currentMonth().flatMapLatest { month ->
            val (from, to) = monthRange(month, zone)
            dao.observeSpent(from.toEpochMilli(), to.toEpochMilli())
        }

    /**
     * Emits the current IST month now, then again whenever it changes.
     *
     * Why it re-checks every minute instead of sleeping until midnight: delay() counts
     * the phone's awake time, not the wall clock. It pauses during deep sleep and doesn't
     * notice when the clock is changed. Checking once a minute is cheap and catches both.
     * (When the screen isn't visible, the list stops collecting after 5 s, and it starts
     * again with a fresh emit when you come back, so sleep is covered that way too.)
     */
    private fun currentMonth(): Flow<YearMonth> = flow {
        while (true) {
            val now = clock.instant()
            emit(YearMonth.from(now.atZone(zone)))
            delay(nextCheckDelay(now, zone).toMillis())
        }
    }.distinctUntilChanged()

    companion object {
        /** [start, end) of a month in [zone], as instants. Pure, so it's unit-tested. */
        fun monthRange(month: YearMonth, zone: ZoneId): Pair<Instant, Instant> =
            month.atDay(1).atStartOfDay(zone).toInstant() to month.plusMonths(1).atDay(1).atStartOfDay(zone).toInstant()

        private val MAX_CHECK_INTERVAL: Duration = Duration.ofMinutes(1)

        /** Wait until the next month starts, but never more than a minute (see currentMonth). */
        fun nextCheckDelay(now: Instant, zone: ZoneId): Duration {
            val nextMonthStart = monthRange(YearMonth.from(now.atZone(zone)), zone).second
            val untilNext = Duration.between(now, nextMonthStart)
            return minOf(untilNext, MAX_CHECK_INTERVAL).coerceAtLeast(Duration.ofMillis(1))
        }
    }

    suspend fun addManual(entry: ManualEntry) {
        require(entry.amountPaise > 0) { "amount must be positive; kind decides the sign" }
        require(entry.kind == TransactionKind.EXPENSE || entry.kind == TransactionKind.INCOME)

        val now = clock.instant()
        val signed = if (entry.kind == TransactionKind.EXPENSE) -entry.amountPaise else entry.amountPaise
        dao.insert(
            TransactionEntity(
                id = Ids.newId(now.toEpochMilli()),
                accountId = entry.accountId,
                amountPaise = signed,
                occurredAt = entry.occurredAt ?: now,
                kind = entry.kind,
                categoryId = entry.categoryId,
                counterpartyRaw = null,
                merchantName = null,
                note = entry.note?.trim()?.takeIf { it.isNotEmpty() },
                externalRef = null,
                transferGroupId = null,
                reviewState = ReviewState.REVIEWED, // I typed it myself, nothing to review
                possibleDuplicateOf = null,
                categorySource = if (entry.categoryId != null) CategorySource.USER else null,
                createdAt = now,
                updatedAt = now,
                deletedAt = null,
                syncState = SyncState.DIRTY,
            )
        )
    }

    suspend fun delete(id: String) = dao.softDelete(id, clock.millis())
}
