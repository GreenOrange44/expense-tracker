package dev.swayam.expensetracker.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.swayam.expensetracker.core.Ids

/**
 * The database itself. `version` is the schema version: whenever an entity changes,
 * bump it and add a Migration (see docs/learn/01-skeleton.md, "Migrations").
 */
@Database(
    entities = [
        AccountEntity::class, CategoryEntity::class, TransactionEntity::class,
        AccountIdentifierEntity::class, RawEventEntity::class, BalanceSnapshotEntity::class,
    ],
    version = 2,
    exportSchema = true,
    autoMigrations = [
        // v1 → v2 only ADDS tables, which Room can work out by comparing
        // schemas/1.json with the new entities. Renames, deletes or data changes would
        // need a hand-written Migration instead. Tested in MigrationTest.
        AutoMigration(from = 1, to = 2),
    ],
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun identifierDao(): IdentifierDao
    abstract fun rawEventDao(): RawEventDao
    abstract fun balanceSnapshotDao(): BalanceSnapshotDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "expense-tracker.db")
                .addCallback(SeedCallback)
                .build()
    }
}

/**
 * Runs exactly once: when the database file is first created (fresh install).
 * Inserts the default categories (product D3) and a Cash account.
 */
private object SeedCallback : RoomDatabase.Callback() {
    private val defaultCategories = listOf(
        "Food & Dining", "Groceries", "Transport", "Shopping", "Bills & Utilities",
        "Rent & Housing", "Health", "Entertainment", "Travel", "Other",
    )

    override fun onCreate(db: SupportSQLiteDatabase) {
        val now = System.currentTimeMillis()
        defaultCategories.forEachIndexed { index, name ->
            db.execSQL(
                """INSERT INTO categories (id, name, icon, sort_order, is_archived, created_at, updated_at, deleted_at, sync_state)
                   VALUES (?, ?, NULL, ?, 0, ?, ?, NULL, 'dirty')""",
                arrayOf<Any>(Ids.deterministic("category:$name"), name, index, now, now),
            )
        }
        db.execSQL(
            """INSERT INTO accounts (id, name, type, institution, is_archived, created_at, updated_at, deleted_at, sync_state)
               VALUES (?, 'Cash', 'cash', NULL, 0, ?, ?, NULL, 'dirty')""",
            arrayOf<Any>(Ids.deterministic("account:cash"), now, now),
        )
    }
}
