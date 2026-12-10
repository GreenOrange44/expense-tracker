package dev.swayam.expensetracker.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.time.Instant

// Each @Entity class = one table. Column names follow docs/schema.md exactly.
// Differences from Postgres (schema §6): no user_id (always me on the phone),
// plus a phone-only sync_state column.
//
// Version 1 (phase 1): accounts, categories, transactions.
// Version 2 (phase 2): + account_identifiers, raw_events, balance_snapshots.
// Each version bump needs a migration (see AppDatabase and docs/learn/02-sms-ingestion.md).

@Entity(
    tableName = "accounts",
    indices = [Index(value = ["name"], unique = true)],
)
data class AccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: AccountType,
    val institution: String?,
    @ColumnInfo(name = "is_archived") val isArchived: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant?,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)

@Entity(
    tableName = "categories",
    indices = [Index(value = ["name"], unique = true)],
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String?,
    @ColumnInfo(name = "sort_order") val sortOrder: Int,
    @ColumnInfo(name = "is_archived") val isArchived: Boolean,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant?,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)

@Entity(
    tableName = "transactions",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["account_id"]),
        ForeignKey(entity = CategoryEntity::class, parentColumns = ["id"], childColumns = ["category_id"]),
    ],
    indices = [
        Index(value = ["occurred_at"]),
        Index(value = ["account_id", "occurred_at"]),
        Index(value = ["category_id"]),
        Index(value = ["transfer_group_id"]),
        // Schema S4: unique per account, and deliberately includes soft-deleted rows.
        Index(value = ["account_id", "external_ref"], unique = true),
    ],
)
data class TransactionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    /** Signed paise: negative = money left the account (schema S1). */
    @ColumnInfo(name = "amount_paise") val amountPaise: Long,
    @ColumnInfo(name = "occurred_at") val occurredAt: Instant,
    val kind: TransactionKind,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "counterparty_raw") val counterpartyRaw: String?,
    @ColumnInfo(name = "merchant_name") val merchantName: String?,
    val note: String?,
    @ColumnInfo(name = "external_ref") val externalRef: String?,
    @ColumnInfo(name = "transfer_group_id") val transferGroupId: String?,
    @ColumnInfo(name = "review_state") val reviewState: ReviewState,
    @ColumnInfo(name = "possible_duplicate_of") val possibleDuplicateOf: String?,
    @ColumnInfo(name = "category_source") val categorySource: CategorySource?,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant?,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)

/**
 * How to recognise my accounts and me in bank messages (schema §4.2).
 * account_id is NULL for identifiers that mean "me" without a specific account,
 * e.g. my name as banks print it (schema S9).
 */
@Entity(
    tableName = "account_identifiers",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["account_id"])],
    indices = [
        // Not unique on (kind, value) alone: two banks CAN give the same last-4 digits.
        Index(value = ["account_id", "kind", "value"], unique = true),
        Index(value = ["kind", "value"]),
    ],
)
data class AccountIdentifierEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String?,
    val kind: IdentifierKind,
    val value: String,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant?,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)

/**
 * Every input exactly as it arrived (schema §4.5). Input columns never change;
 * only the processing columns (parse_status … transaction_id) are updated.
 */
@Entity(
    tableName = "raw_events",
    foreignKeys = [ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["transaction_id"])],
    indices = [
        Index(value = ["fingerprint"], unique = true),
        Index(value = ["parse_status"]),
        Index(value = ["transaction_id"]),
    ],
)
data class RawEventEntity(
    @PrimaryKey val id: String,
    val source: RawSource,
    /** SMS sender ("VM-HDFCBK-S") or app package. */
    val origin: String,
    val body: String,
    @ColumnInfo(name = "received_at") val receivedAt: Instant,
    val fingerprint: String,
    // --- processing state ---
    @ColumnInfo(name = "parse_status") val parseStatus: ParseStatus,
    @ColumnInfo(name = "parser_version") val parserVersion: Int?,
    @ColumnInfo(name = "parse_error") val parseError: String?,
    @ColumnInfo(name = "transaction_id") val transactionId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)

/** A balance observed at a moment: typed in by me, or the "Avl bal" in an SMS (schema §4.7). */
@Entity(
    tableName = "balance_snapshots",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["account_id"]),
        ForeignKey(entity = RawEventEntity::class, parentColumns = ["id"], childColumns = ["raw_event_id"]),
    ],
    indices = [
        Index(value = ["account_id", "as_of", "source"], unique = true),
        Index(value = ["raw_event_id"]),
    ],
)
data class BalanceSnapshotEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "account_id") val accountId: String,
    @ColumnInfo(name = "balance_paise") val balancePaise: Long,
    @ColumnInfo(name = "as_of") val asOf: Instant,
    val source: SnapshotSource,
    @ColumnInfo(name = "raw_event_id") val rawEventId: String?,
    @ColumnInfo(name = "created_at") val createdAt: Instant,
    @ColumnInfo(name = "updated_at") val updatedAt: Instant,
    @ColumnInfo(name = "deleted_at") val deletedAt: Instant?,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
)
