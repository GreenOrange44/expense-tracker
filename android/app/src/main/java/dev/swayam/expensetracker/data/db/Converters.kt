package dev.swayam.expensetracker.data.db

import androidx.room.TypeConverter
import java.time.Instant

/**
 * SQLite only knows INTEGER, REAL, TEXT and BLOB. Room calls these functions to turn
 * our Kotlin types into those column types and back (schema §6).
 */
class Converters {
    // Instant <-> epoch milliseconds (always UTC; converted to IST only for display)
    @TypeConverter fun instantToLong(value: Instant?): Long? = value?.toEpochMilli()
    @TypeConverter fun longToInstant(value: Long?): Instant? = value?.let(Instant::ofEpochMilli)

    @TypeConverter fun accountTypeToDb(v: AccountType): String = v.dbValue
    @TypeConverter fun dbToAccountType(v: String): AccountType = AccountType.entries.first { it.dbValue == v }

    @TypeConverter fun kindToDb(v: TransactionKind): String = v.dbValue
    @TypeConverter fun dbToKind(v: String): TransactionKind = TransactionKind.entries.first { it.dbValue == v }

    @TypeConverter fun reviewToDb(v: ReviewState): String = v.dbValue
    @TypeConverter fun dbToReview(v: String): ReviewState = ReviewState.entries.first { it.dbValue == v }

    @TypeConverter fun categorySourceToDb(v: CategorySource?): String? = v?.dbValue
    @TypeConverter fun dbToCategorySource(v: String?): CategorySource? =
        v?.let { s -> CategorySource.entries.first { it.dbValue == s } }

    @TypeConverter fun syncToDb(v: SyncState): String = v.dbValue
    @TypeConverter fun dbToSync(v: String): SyncState = SyncState.entries.first { it.dbValue == v }

    @TypeConverter fun identifierKindToDb(v: IdentifierKind): String = v.dbValue
    @TypeConverter fun dbToIdentifierKind(v: String): IdentifierKind = IdentifierKind.entries.first { it.dbValue == v }

    @TypeConverter fun rawSourceToDb(v: RawSource): String = v.dbValue
    @TypeConverter fun dbToRawSource(v: String): RawSource = RawSource.entries.first { it.dbValue == v }

    @TypeConverter fun parseStatusToDb(v: ParseStatus): String = v.dbValue
    @TypeConverter fun dbToParseStatus(v: String): ParseStatus = ParseStatus.entries.first { it.dbValue == v }

    @TypeConverter fun snapshotSourceToDb(v: SnapshotSource): String = v.dbValue
    @TypeConverter fun dbToSnapshotSource(v: String): SnapshotSource = SnapshotSource.entries.first { it.dbValue == v }
}
