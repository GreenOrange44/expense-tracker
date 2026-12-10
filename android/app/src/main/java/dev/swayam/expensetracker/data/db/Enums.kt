package dev.swayam.expensetracker.data.db

// Each enum stores the exact lowercase text the Postgres CHECK constraints expect
// (schema §2), so syncing never needs to translate values.

enum class AccountType(val dbValue: String) { BANK("bank"), CASH("cash"), BROKER("broker") }

enum class TransactionKind(val dbValue: String) {
    EXPENSE("expense"), INCOME("income"), TRANSFER("transfer"), TRADE("trade"), ADJUSTMENT("adjustment")
}

enum class ReviewState(val dbValue: String) { UNREVIEWED("unreviewed"), REVIEWED("reviewed") }

enum class CategorySource(val dbValue: String) { RULE("rule"), USER("user") }

/** Phone-only column (schema §6): has this row been pushed to Supabase yet? */
enum class SyncState(val dbValue: String) { DIRTY("dirty"), SYNCED("synced") }

/** What an account_identifiers row means (schema §4.2, plus S9). */
enum class IdentifierKind(val dbValue: String) {
    /** My UPI ID, e.g. "name@okhdfcbank". */
    VPA("vpa"),
    /** Last 4 digits of an account number: how bank SMS name the account. */
    ACCOUNT_LAST4("account_last4"),
    /** My name as banks print it ("SWAYAM CHAURASIA"). Means "me", not a specific account. */
    HOLDER_NAME("holder_name"),
}

enum class RawSource(val dbValue: String) { SMS("sms"), NOTIFICATION("notification") }

enum class ParseStatus(val dbValue: String) {
    PENDING("pending"), PARSED("parsed"), FAILED("failed"), IGNORED("ignored")
}

enum class SnapshotSource(val dbValue: String) { MANUAL("manual"), SMS("sms"), DHAN("dhan") }
