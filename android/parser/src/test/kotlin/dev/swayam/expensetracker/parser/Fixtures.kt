package dev.swayam.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import java.time.Instant

// Anonymised copies of real SMS (names, account digits and refs changed; format kept exactly).
// The real samples stay out of git (sms-sample.txt is in .gitignore).

/** 10 Dec 2026, 14:00 IST */
val RECEIVED: Instant = Instant.parse("2026-12-10T08:30:00Z")

const val BANK_SENDER = "VM-HDFCBK-S"

fun parse(parser: MessageParser, body: String, receivedAt: Instant = RECEIVED, origin: String = BANK_SENDER): ParseResult {
    check(parser.canParse(origin, body)) { "parser should accept this message" }
    return parser.parse(origin, body, receivedAt)
}

fun ParseResult.txn(): ParsedTransaction = when (this) {
    is ParseResult.Parsed -> transaction
    else -> { fail("expected Parsed but was $this"); error("unreachable") }
}

fun assertIgnored(result: ParseResult) {
    if (result !is ParseResult.Ignored) fail("expected Ignored but was $result")
}

fun assertFailed(result: ParseResult) {
    if (result !is ParseResult.Failed) fail("expected Failed but was $result")
}

fun ist(localDateTime: String): Instant = Instant.parse("${localDateTime}+05:30".let {
    java.time.OffsetDateTime.parse(it).toInstant().toString()
})

fun assertTxn(
    t: ParsedTransaction, amountPaise: Long, account: String, counterparty: String?, ref: String?, balance: Long?,
) {
    assertEquals("amount", amountPaise, t.amountPaise)
    assertEquals("account", account, t.accountLast4)
    assertEquals("counterparty", counterparty, t.counterparty)
    assertEquals("ref", ref, t.externalRef)
    assertEquals("balance", balance, t.availableBalancePaise)
}
