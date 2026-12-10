package dev.swayam.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Test

class IdfcParserTest {
    private val parser = IdfcParser()

    @Test fun `UPI debit with payee, RRN and balance`() {
        val body = "Your A/c XX7788 debited by Rs. 100.00 on 28/07/26; MS SANTOSH CAFE AND credited. RRN 802916528123. Available balance Rs. 9,141.55. Team IDFC FIRST Bank"
        assertTxn(parse(parser, body).txn(), -10000, "7788", "MS SANTOSH CAFE AND", "802916528123", 914155)
    }

    @Test fun `tiny UPI debit`() {
        val body = "Your A/c XX7788 debited by Rs. 2.00 on 27/03/26; SRINIVASA RAO PALAKA credited. RRN 698833991234. Available balance Rs. 31,501.23. Team IDFC FIRST Bank"
        assertTxn(parse(parser, body).txn(), -200, "7788", "SRINIVASA RAO PALAKA", "698833991234", 3150123)
    }

    @Test fun `monthly interest is income with no ref`() {
        val body = "Monthly interest of INR.51.00 earned on your Savings A/c XX7788 has been credited to your A/C on 31/07/26. New bal: INR.12,192.55. IDFC FIRST Bank"
        assertTxn(parse(parser, body).txn(), 5100, "7788", "Interest", null, 1219255)
    }

    @Test fun `plain debit with time, long masked account`() {
        val body = "Your A/C XXXXX147788 is debited by INR 300.00 on 20/09/25 08:09. New Bal :INR 5,224.17. Call us on 180010888 for dispute. Team IDFC FIRST Bank"
        val t = parse(parser, body).txn()
        assertTxn(t, -30000, "7788", null, null, 522417)
        assertEquals(ist("2025-09-20T08:09:00"), t.occurredAt)
    }

    @Test fun `plain credit with time`() {
        val body = "Your A/C XXXXX147788 is credited with INR 4,000.00 on 30/07/26 09:11. Your new balance is INR 13,141.55. Team IDFC FIRST Bank"
        val t = parse(parser, body).txn()
        assertTxn(t, 400000, "7788", null, null, 1314155)
        assertEquals(ist("2026-07-30T09:11:00"), t.occurredAt)
    }
}
