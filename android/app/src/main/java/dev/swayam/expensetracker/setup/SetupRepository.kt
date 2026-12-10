package dev.swayam.expensetracker.setup

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import dev.swayam.expensetracker.core.Identity
import dev.swayam.expensetracker.core.Ids
import dev.swayam.expensetracker.data.db.AccountEntity
import dev.swayam.expensetracker.data.db.AccountIdentifierEntity
import dev.swayam.expensetracker.data.db.AccountType
import dev.swayam.expensetracker.data.db.AppDatabase
import dev.swayam.expensetracker.data.db.IdentifierKind
import dev.swayam.expensetracker.data.db.IdentifierRow
import dev.swayam.expensetracker.data.db.SyncState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Clock

/** A simple id + label pair, so screens don't depend on database entity classes. */
data class Choice(val id: String, val label: String)

data class AccountSummary(val id: String, val name: String, val institution: String?, val last4: List<String>)

/** The "Setup" group from schema §3: accounts, identifiers, categories. */
class SetupRepository(private val db: AppDatabase, private val clock: Clock) {
    private val accountDao = db.accountDao()
    private val categoryDao = db.categoryDao()
    private val identifierDao = db.identifierDao()

    fun observeAccounts(): Flow<List<Choice>> =
        accountDao.observeActive().map { list -> list.map { Choice(it.id, it.name) } }

    fun observeCategories(): Flow<List<Choice>> =
        categoryDao.observeActive().map { list -> list.map { Choice(it.id, it.name) } }

    fun observeAccountSummaries(): Flow<List<AccountSummary>> =
        combine(accountDao.observeActive(), identifierDao.observeAll()) { accounts, ids ->
            accounts.map { a ->
                AccountSummary(
                    id = a.id, name = a.name, institution = a.institution,
                    last4 = ids.filter { it.accountId == a.id && it.kind == IdentifierKind.ACCOUNT_LAST4 }.map { it.value },
                )
            }
        }

    /** "This is me" identifiers: my name as banks print it, my UPI IDs. */
    fun observeSelfIdentifiers(): Flow<List<IdentifierRow>> =
        identifierDao.observeAll().map { rows -> rows.filter { it.kind != IdentifierKind.ACCOUNT_LAST4 } }

    /** Creates the account AND its last-4 identifier together, in one database transaction. */
    suspend fun addBankAccount(name: String, institution: String, last4: String): Result<Unit> {
        if (!Regex("\\d{4}").matches(last4)) return Result.failure(IllegalArgumentException("Enter exactly 4 digits"))
        if (name.isBlank()) return Result.failure(IllegalArgumentException("Enter a name"))
        val now = clock.instant()
        val accountId = Ids.newId(now.toEpochMilli())
        return try {
            db.withTransaction {
                accountDao.insert(
                    AccountEntity(accountId, name.trim(), AccountType.BANK, institution, false, now, now, null, SyncState.DIRTY)
                )
                identifierDao.insert(
                    AccountIdentifierEntity(Ids.newId(now.toEpochMilli()), accountId, IdentifierKind.ACCOUNT_LAST4, last4, now, now, null, SyncState.DIRTY)
                )
            }
            Result.success(Unit)
        } catch (e: SQLiteConstraintException) {
            // The unique index on accounts.name did its job.
            Result.failure(IllegalArgumentException("An account called \"${name.trim()}\" already exists"))
        }
    }

    suspend fun addSelfIdentifier(kind: IdentifierKind, value: String): Result<Unit> {
        require(kind != IdentifierKind.ACCOUNT_LAST4)
        val cleaned = value.trim()
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("Enter a value"))
        if (kind == IdentifierKind.VPA && !Regex("[^@\\s]+@[^@\\s]+").matches(cleaned)) {
            return Result.failure(IllegalArgumentException("A UPI ID looks like name@bank"))
        }
        // The unique key can't catch this: account_id is NULL here, and SQL treats NULLs as
        // all different. So the app checks, using the same comparison the pipeline matches with.
        if (Identity.normalize(cleaned) in identifierDao.selfValues().map(Identity::normalize)) {
            return Result.failure(IllegalArgumentException("Already added"))
        }
        val now = clock.instant()
        identifierDao.insert(
            AccountIdentifierEntity(Ids.newId(now.toEpochMilli()), null, kind, cleaned, now, now, null, SyncState.DIRTY)
        )
        return Result.success(Unit)
    }

    suspend fun removeIdentifier(id: String) = identifierDao.softDelete(id, clock.millis())
}
