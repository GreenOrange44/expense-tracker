package dev.swayam.expensetracker.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import java.time.Instant

// A DAO is an interface: you write the SQL, and Room's code generator (KSP) writes the
// class that implements it at build time. You can read the generated code under
// app/build/generated/ksp/.
//
// Two kinds of functions:
//   - returns Flow<…>   → "observe": Room re-runs the query and emits again whenever a
//                          table it reads changes. That's how the screen updates itself.
//   - `suspend fun`      → one-off read/write, run off the main thread.

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE deleted_at IS NULL AND is_archived = 0 ORDER BY name")
    fun observeActive(): Flow<List<AccountEntity>>

    @Insert
    suspend fun insert(account: AccountEntity)

    /** "Which of my accounts is HDFC ending 5352?" Used by the ingestion pipeline. */
    @Query(
        """
        SELECT a.* FROM accounts a
        JOIN account_identifiers i ON i.account_id = a.id
        WHERE a.institution = :institution AND i.kind = 'account_last4' AND i.value = :last4
          AND a.deleted_at IS NULL AND i.deleted_at IS NULL
        LIMIT 1
        """
    )
    suspend fun findByBankAndLast4(institution: String, last4: String): AccountEntity?
}

/** An identifier plus the name of its account (if any), for the Accounts screen. */
data class IdentifierRow(
    val id: String,
    val kind: IdentifierKind,
    val value: String,
    @ColumnInfo(name = "account_id") val accountId: String?,
    @ColumnInfo(name = "account_name") val accountName: String?,
)

@Dao
interface IdentifierDao {
    @Insert
    suspend fun insert(identifier: AccountIdentifierEntity)

    @Query(
        """
        SELECT i.id, i.kind, i.value, i.account_id, a.name AS account_name
        FROM account_identifiers i LEFT JOIN accounts a ON a.id = i.account_id
        WHERE i.deleted_at IS NULL
        ORDER BY i.kind, i.value
        """
    )
    fun observeAll(): Flow<List<IdentifierRow>>

    /** Identifiers that mean "this is me": used to spot self-transfers. */
    @Query("SELECT value FROM account_identifiers WHERE deleted_at IS NULL AND kind IN ('vpa', 'holder_name')")
    suspend fun selfValues(): List<String>

    @Query("UPDATE account_identifiers SET deleted_at = :nowMillis, updated_at = :nowMillis, sync_state = 'dirty' WHERE id = :id")
    suspend fun softDelete(id: String, nowMillis: Long)
}

/** Counts for the "needs attention" card. */
data class FailedSummary(
    val count: Int,
    @ColumnInfo(name = "latest_error") val latestError: String?,
)

@Dao
interface RawEventDao {
    /** IGNORE: if the fingerprint already exists (same SMS seen twice), do nothing and return -1. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: RawEventEntity): Long

    @Query("SELECT * FROM raw_events WHERE parse_status = 'pending' ORDER BY received_at LIMIT :limit")
    suspend fun pending(limit: Int): List<RawEventEntity>

    @Query(
        """
        UPDATE raw_events
        SET parse_status = :status, parser_version = :parserVersion, parse_error = :error,
            transaction_id = :transactionId, updated_at = :nowMillis, sync_state = 'dirty'
        WHERE id = :id
        """
    )
    suspend fun markProcessed(
        id: String, status: ParseStatus, parserVersion: Int?, error: String?, transactionId: String?, nowMillis: Long,
    )

    /** Newest message we've stored from this source: where the next inbox catch-up resumes. */
    @Query("SELECT MAX(received_at) FROM raw_events WHERE source = :source")
    suspend fun latestReceivedAt(source: RawSource): Long?

    /** Re-parse = put failed events back in the queue (architecture §3.1, property 1). */
    @Query("UPDATE raw_events SET parse_status = 'pending' WHERE parse_status = 'failed'")
    suspend fun requeueFailed(): Int

    @Query(
        """
        SELECT COUNT(*) AS count,
               (SELECT parse_error FROM raw_events WHERE parse_status = 'failed' ORDER BY received_at DESC LIMIT 1) AS latest_error
        FROM raw_events WHERE parse_status = 'failed'
        """
    )
    fun observeFailed(): Flow<FailedSummary>
}

@Dao
interface BalanceSnapshotDao {
    /** IGNORE: the same SMS processed twice must not create a second snapshot. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(snapshot: BalanceSnapshotEntity): Long
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE deleted_at IS NULL AND is_archived = 0 ORDER BY sort_order")
    fun observeActive(): Flow<List<CategoryEntity>>
}

/** A read model for the list screen: one transaction joined with its account and category names. */
data class TransactionListRow(
    val id: String,
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "occurred_at") val occurredAt: Instant,
    val kind: TransactionKind,
    val note: String?,
    @ColumnInfo(name = "merchant_name") val merchantName: String?,
    @ColumnInfo(name = "counterparty_raw") val counterpartyRaw: String?,
    @ColumnInfo(name = "review_state") val reviewState: ReviewState,
    @ColumnInfo(name = "category_name") val categoryName: String?,
    @ColumnInfo(name = "account_name") val accountName: String,
)

@Dao
interface TransactionDao {
    @Insert
    suspend fun insert(transaction: TransactionEntity)

    @Query(
        """
        SELECT t.id, t.amount_paise, t.occurred_at, t.kind, t.note, t.merchant_name,
               t.counterparty_raw, t.review_state,
               c.name AS category_name, a.name AS account_name
        FROM transactions t
        JOIN accounts a ON a.id = t.account_id
        LEFT JOIN categories c ON c.id = t.category_id
        WHERE t.deleted_at IS NULL
        ORDER BY t.occurred_at DESC
        LIMIT :limit
        """
    )
    fun observeRecent(limit: Int): Flow<List<TransactionListRow>>

    /** "Where did my money go?" for a time range (schema §5.1). Refunds net out (S3). */
    @Query(
        """
        SELECT COALESCE(-SUM(amount_paise), 0) FROM transactions
        WHERE kind = 'expense' AND deleted_at IS NULL
          AND occurred_at >= :fromMillis AND occurred_at < :toMillis
        """
    )
    fun observeSpent(fromMillis: Long, toMillis: Long): Flow<Long>

    /**
     * Deliberately does NOT filter out deleted rows: if I deleted a transaction, its SMS
     * being processed again must find the deleted row and not create a new one (schema S4).
     */
    @Query("SELECT * FROM transactions WHERE account_id = :accountId AND external_ref = :ref LIMIT 1")
    suspend fun findByRef(accountId: String, ref: String): TransactionEntity?

    /** The other half of a possible transfer: the opposite amount, in ANOTHER of my accounts, around the same time. */
    @Query(
        """
        SELECT * FROM transactions
        WHERE account_id != :accountId AND amount_paise = :amountPaise
          AND transfer_group_id IS NULL AND deleted_at IS NULL
          AND occurred_at BETWEEN :fromMillis AND :toMillis
        """
    )
    suspend fun transferCandidates(accountId: String, amountPaise: Long, fromMillis: Long, toMillis: Long): List<TransactionEntity>

    @Query(
        """
        UPDATE transactions SET kind = 'transfer', transfer_group_id = :groupId, category_id = NULL,
               updated_at = :nowMillis, sync_state = 'dirty'
        WHERE id = :id
        """
    )
    suspend fun markTransfer(id: String, groupId: String?, nowMillis: Long)

    @Query("SELECT * FROM transactions WHERE id = :id")
    suspend fun get(id: String): TransactionEntity?

    /** Candidates for "is this actually a payment to myself?" after I add a new identifier. */
    @Query(
        """
        SELECT * FROM transactions
        WHERE kind IN ('expense', 'income') AND counterparty_raw IS NOT NULL AND deleted_at IS NULL
        """
    )
    suspend fun withCounterparty(): List<TransactionEntity>

    /** Soft delete (architecture §4.2): mark the row instead of removing it, so sync can tell Supabase. */
    @Query("UPDATE transactions SET deleted_at = :nowMillis, updated_at = :nowMillis, sync_state = 'dirty' WHERE id = :id")
    suspend fun softDelete(id: String, nowMillis: Long)
}
