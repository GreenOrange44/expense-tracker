package dev.swayam.expensetracker.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Instant

class HdfcParserTest {
    private val parser = HdfcParser()

    private val upiSent = """
        Sent Rs.2400.00
        From HDFC Bank A/C *4321
        To Rahul  Verma
        On 10/12/26
        Ref 778869881234
        Not You?
        Call 18002586161/SMS BLOCK UPI to 7308080808
    """.trimIndent()

    @Test fun `UPI sent - debit with payee name and ref`() {
        val t = parse(parser, upiSent).txn()
        assertTxn(t, amountPaise = -240000, account = "4321", counterparty = "Rahul Verma", ref = "778869881234", balance = null)
        assertEquals("same day: use the SMS timestamp", RECEIVED, t.occurredAt)
    }

    @Test fun `UPI sent - same message with line breaks flattened to spaces`() {
        val t = parse(parser, upiSent.replace("\n", " ")).txn()
        assertTxn(t, amountPaise = -240000, account = "4321", counterparty = "Rahul Verma", ref = "778869881234", balance = null)
    }

    @Test fun `UPI sent - SMS delivered a day late keeps the date from the text`() {
        val lateDelivery = Instant.parse("2026-12-11T03:00:00Z")
        val t = parse(parser, upiSent, receivedAt = lateDelivery).txn()
        assertEquals(ist("2026-12-10T12:00:00"), t.occurredAt)
    }

    @Test fun `UPI credit - from VPA with UPI ref`() {
        val body = "Credit Alert!\nRs.5000.00 credited to HDFC Bank A/c XX4321 on 12-05-26 from VPA 9800012345@ptyes (UPI 302410621234)"
        val t = parse(parser, body).txn()
        assertTxn(t, 500000, "4321", "9800012345@ptyes", "302410621234", null)
        assertEquals(ist("2026-05-12T12:00:00"), t.occurredAt)
    }

    @Test fun `salary deposit - month name date and available balance`() {
        val body = "Update! INR 45,273.00 deposited in HDFC Bank A/c XX4321 on 30-NOV-26 for ACME SOFTWARE PRIVATE LIMITED-SALARY FOR NOV2026-2153438593.Avl bal INR 52,937.72. Cheque deposits in A/C are subject to clearing"
        val t = parse(parser, body).txn()
        assertTxn(t, 4527300, "4321", "ACME SOFTWARE PRIVATE LIMITED-SALARY FOR NOV2026-2153438593", null, 5293772)
    }

    @Test fun `low balance fee notice is ignored, not guessed`() {
        val body = "Low Balance Alert!\nRs.40.72 +GST charged for low balance in your HDFC Bank A/c X4321. Balance as of MAY-25 Rs.4321.35\nMaintain Rs.5000 to avoid charges"
        assertIgnored(parse(parser, body))
    }

    @Test fun `OTP is refused at the door, so it is never stored`() =
        assertFalse(parser.canParse(BANK_SENDER, "123456 is your OTP for login to HDFC Bank NetBanking. Do not share."))

    @Test fun `OTP is still ignored if parse is called directly`() =
        assertIgnored(parser.parse(BANK_SENDER, "123456 is your OTP for login to HDFC Bank NetBanking. Do not share.", RECEIVED))

    @Test fun `unknown format that moves money is Failed so it shows up for fixing`() =
        assertFailed(parse(parser, "Rs 999 debited from HDFC Bank card 1234 at SOMESHOP"))

    @Test fun `SMS from a phone number is rejected even if it mentions HDFC Bank`() =
        assertFalse(parser.canParse("+919876543210", upiSent))
}
