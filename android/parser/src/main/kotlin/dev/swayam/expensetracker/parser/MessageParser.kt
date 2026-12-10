package dev.swayam.expensetracker.parser

import java.time.Instant

/**
 * The contract every bank/app parser implements.
 *
 * Pure input → output: no database, no Android, no clock. Given the same message it
 * always returns the same result, which is what makes re-parsing old raw_events safe.
 */
interface MessageParser {
    /** Institution id, matching accounts.institution: "hdfc", "idfc", "union". */
    val bank: String

    /** Bump when parsing logic changes, so old raw_events can be re-parsed (schema §4.5). */
    val version: Int

    /** "Is this message mine to parse?" Checks the sender AND the text. */
    fun canParse(origin: String, body: String): Boolean

    fun parse(origin: String, body: String, receivedAt: Instant): ParseResult
}

/** Maps 1:1 to raw_events.parse_status: parsed / ignored / failed. */
sealed interface ParseResult {
    data class Parsed(val transaction: ParsedTransaction) : ParseResult

    /** Not a transaction at all, e.g. an OTP, a promotion or a scheduled-payment notice. */
    data class Ignored(val reason: String) : ParseResult

    /** Looked like a transaction but we couldn't understand it: a parser bug or a new format. */
    data class Failed(val error: String) : ParseResult
}

/** Only what the message itself says. Matching to accounts/categories happens later in the pipeline. */
data class ParsedTransaction(
    val bank: String,
    /** Signed: negative = money left the account (schema S1). */
    val amountPaise: Long,
    val occurredAt: Instant,
    /** Last 4 digits of MY account, e.g. "5352" from "A/C *5352" or "XXXXX140579". */
    val accountLast4: String,
    /** The other side as the bank printed it: a name ("RAMA STORES") or a UPI ID ("x@ptyes"). */
    val counterparty: String?,
    /** UPI / bank reference number, if the message has one. */
    val externalRef: String?,
    /** "Avl bal" if the message includes it: becomes a balance_snapshot. */
    val availableBalancePaise: Long?,
)

/** All parsers the app knows. The pipeline asks each one "canParse?" in order. */
object BankParsers {
    val all: List<MessageParser> = listOf(HdfcParser(), IdfcParser(), UnionBankParser())
}
