package dev.swayam.expensetracker.transactions.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.swayam.expensetracker.data.db.FailedSummary
import dev.swayam.expensetracker.data.db.RawEventDao
import dev.swayam.expensetracker.data.db.TransactionListRow
import dev.swayam.expensetracker.ingestion.IngestionPipeline
import dev.swayam.expensetracker.ingestion.IngestionScheduler
import dev.swayam.expensetracker.transactions.TransactionRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

data class DaySection(val date: LocalDate, val rows: List<TransactionListRow>)

/** Everything the list screen needs to draw itself, in one immutable object. */
data class TransactionListUiState(
    val isLoading: Boolean = true,
    val spentThisMonthPaise: Long = 0,
    val sections: List<DaySection> = emptyList(),
    /** Bank SMS that couldn't be turned into transactions (e.g. account not set up yet). */
    val failed: FailedSummary = FailedSummary(0, null),
    /** Where dates are shown (IST, product principle). The detail sheet formats times with it. */
    val zone: ZoneId = ZoneId.of("Asia/Kolkata"),
)

class TransactionListViewModel(
    private val repository: TransactionRepository,
    rawEvents: RawEventDao,
    private val pipeline: IngestionPipeline,
    private val scheduler: IngestionScheduler,
    private val zone: ZoneId,
) : ViewModel() {

    /**
     * Two database Flows combined into one screen state. Whenever either query emits
     * (because the table changed), this recomputes and the screen redraws.
     *
     * stateIn(...) turns it into a StateFlow: it always holds a "current value" the UI
     * can read right away. WhileSubscribed(5_000) keeps the database queries running
     * for 5 s after the screen stops watching. A screen rotation takes less than that,
     * so the queries don't restart on every rotation.
     */
    val uiState: StateFlow<TransactionListUiState> =
        combine(
            repository.observeRecent(), repository.observeSpentThisMonth(), rawEvents.observeFailed(),
        ) { rows, spent, failed ->
            TransactionListUiState(
                isLoading = false,
                spentThisMonthPaise = spent,
                failed = failed,
                zone = zone,
                sections = rows
                    .groupBy { it.occurredAt.atZone(zone).toLocalDate() } // keeps newest-first order
                    .map { (date, dayRows) -> DaySection(date, dayRows) },
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TransactionListUiState())

    /** SMS permission was just granted: import the inbox history (product §5 backfill). */
    fun onSmsPermissionGranted() = scheduler.backfillInbox()

    fun retryFailed() {
        viewModelScope.launch {
            pipeline.requeueFailed()
            scheduler.processSoon()
        }
    }

    fun delete(id: String) {
        // viewModelScope: cancelled automatically when this ViewModel is destroyed.
        viewModelScope.launch { repository.delete(id) }
    }
}
