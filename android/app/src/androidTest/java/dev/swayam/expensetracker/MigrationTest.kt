package dev.swayam.expensetracker

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.swayam.expensetracker.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migrations run on the user's phone at startup, unattended, against real data. So each
 * one gets a test: build the OLD schema from app/schemas/1.json, put data in it, migrate,
 * then check that (a) the result matches the NEW schema exactly and (b) the data survived.
 *
 * Run on the emulator: ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val dbName = "migration-test.db"

    @get:Rule
    val helper = MigrationTestHelper(InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java)

    @Test
    fun v1_to_v2_keeps_transactions_and_adds_tables() {
        helper.createDatabase(dbName, 1).apply {
            execSQL("INSERT INTO accounts VALUES ('acc-1', 'Cash', 'cash', NULL, 0, 0, 0, NULL, 'dirty')")
            execSQL(
                """INSERT INTO transactions (id, account_id, amount_paise, occurred_at, kind, review_state, created_at, updated_at, sync_state)
                   VALUES ('txn-1', 'acc-1', -2000, 1000, 'expense', 'reviewed', 1000, 1000, 'dirty')"""
            )
            close()
        }

        // validateDroppedTables = true: fail if the migrated schema differs from 2.json at all.
        val db = helper.runMigrationsAndValidate(dbName, 2, true)

        db.query("SELECT amount_paise FROM transactions WHERE id = 'txn-1'").use {
            it.moveToFirst()
            assertEquals(-2000L, it.getLong(0))
        }
        db.query("SELECT COUNT(*) FROM raw_events").use {
            it.moveToFirst()
            assertEquals(0, it.getInt(0))
        }
        db.close()
    }
}
