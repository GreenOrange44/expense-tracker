package dev.swayam.expensetracker.parser

import java.time.Instant

/** HDFC Bank. Formats seen in real SMS (see HdfcParserTest for the exact samples). */
class HdfcParser : BankSmsParser(bank = "hdfc", signature = "HDFC Bank") {
    override val version = 2 // v2: tolerate flattened line breaks

    override fun parseKnownFormats(text: String, receivedAt: Instant): ParseResult? {
        // Not transactions, even though they mention money:
        if (LOW_BALANCE_FEE.containsMatchIn(text)) {
            // The amount excludes GST, so it isn't the real debit. The real one shows up as a
            // gap in balance checks (product D4) rather than us guessing the GST.
            return ParseResult.Ignored("Low-balance fee notice (amount excludes GST)")
        }

        UPI_SENT.find(text)?.destructured?.let { (amount, account, to, date, ref) ->
            return parsed(
                amountPaise = -toPaise(amount),
                occurredAt = SmsDates.resolve(SmsDates.date(date, "dd/MM/yy"), receivedAt),
                account = account, counterparty = cleanName(to), ref = ref, balancePaise = null,
            )
        }
        UPI_CREDIT.find(text)?.destructured?.let { (amount, account, date, vpa, ref) ->
            return parsed(
                amountPaise = toPaise(amount),
                occurredAt = SmsDates.resolve(SmsDates.date(date, "dd-MM-yy"), receivedAt),
                account = account, counterparty = vpa, ref = ref, balancePaise = null,
            )
        }
        DEPOSIT.find(text)?.destructured?.let { (amount, account, date, from, balance) ->
            return parsed(
                amountPaise = toPaise(amount),
                occurredAt = SmsDates.resolve(SmsDates.date(date, "dd-MMM-yy"), receivedAt),
                account = account, counterparty = cleanName(from), ref = null, balancePaise = toPaise(balance),
            )
        }
        return null
    }

    private companion object {
        // Sent Rs.2400.00 / From HDFC Bank A/C *5352 / To NAME / On 10/12/26 / Ref 778869880000
        // (\s+ between parts, not \n: some phones flatten multi-line SMS into one line.
        //  "(.+?)\s+On\s+dd/mm/yy" stops at the first " On <date>", which a name can't contain.)
        val UPI_SENT = Regex(
            """Sent\s+Rs\.?\s*$AMOUNT\s+From HDFC Bank A/C\s*([*X\d]+)\s+To\s+(.+?)\s+On\s+(\d{2}/\d{2}/\d{2})\s+Ref\s+(\d+)""",
            RegexOption.IGNORE_CASE,
        )
        // Rs.5000.00 credited to HDFC Bank A/c XX5352 on 12-05-26 from VPA x@ptyes (UPI 302410620000)
        val UPI_CREDIT = Regex(
            """Rs\.?\s*$AMOUNT credited to HDFC Bank A/c ([*X\d]+) on (\d{2}-\d{2}-\d{2}) from VPA (\S+) \(UPI (\d+)\)""",
            RegexOption.IGNORE_CASE,
        )
        // INR 45,273.00 deposited in HDFC Bank A/c XX5352 on 30-NOV-26 for ACME-SALARY….Avl bal INR 12,937.72.
        val DEPOSIT = Regex(
            """INR\s*$AMOUNT deposited in HDFC Bank A/c ([*X\d]+) on (\d{2}-[A-Za-z]{3}-\d{2}) for (.+?)\.\s*Avl bal INR\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
        val LOW_BALANCE_FEE = Regex("""charged for low balance""", RegexOption.IGNORE_CASE)
    }
}
