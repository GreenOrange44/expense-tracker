package dev.swayam.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Test

class UnionBankParserTest {
    private val parser = UnionBankParser()

    @Test fun `credit with full timestamp, ref and balance`() {
        val body = "A/c *0042 Credited for Rs:716.00 on 07-12-2026 08:33:49 by Mob Bk ref no 634143421234 Avl Bal Rs:2867.23.Never Share OTP/PIN/CVV-Union Bank of India"
        val t = parse(parser, body).txn()
        assertTxn(t, 71600, "0042", null, "634143421234", 286723)
        assertEquals(ist("2026-12-07T08:33:49"), t.occurredAt)
    }

    @Test fun `debit`() {
        val body = "A/c *0042 Debited for Rs:120.00 on 06-07-2025 21:14:07 by Mob Bk ref no 761064004123 Avl Bal Rs:8320.03.If not you, Call 1800222243 -Union Bank of India"
        assertTxn(parse(parser, body).txn(), -12000, "0042", null, "761064004123", 832003)
    }

    @Test fun `scheduled AutoPay notice is NOT a debit`() {
        val body = "Dear Customer,UPI AutoPay for Spotify In debit of Rs.59.00 is scheduled on 13/08/2026. Please ensure sufficient balance in your account-Union Bank of India"
        assertIgnored(parse(parser, body))
    }

    @Test fun `scheduled AutoPay notice, other wording`() {
        val body = "Dear Customer,UPI AutoPay for Google debit of Rs.489.00 is scheduled on 20/07/2026. Please ensure sufficient balance in your account-Union Bank of India"
        assertIgnored(parse(parser, body))
    }
}
