package dev.swayam.expensetracker.parser

import java.time.Instant

/** Union Bank of India. One transaction format, plus AutoPay notices that are NOT transactions. */
class UnionBankParser : BankSmsParser(bank = "union", signature = "Union Bank of India") {
    override val version = 1

    override fun parseKnownFormats(text: String, receivedAt: Instant): ParseResult? {
        if (AUTOPAY_SCHEDULED.containsMatchIn(text)) {
            // A future mandate. The real debit arrives later as its own SMS; counting this
            // one too would double-count.
            return ParseResult.Ignored("Scheduled AutoPay notice, not a debit yet")
        }
        TRANSACTION.find(text)?.destructured?.let { (account, direction, amount, dateTime, ref, balance) ->
            val paise = toPaise(amount)
            return parsed(
                amountPaise = if (direction.equals("Debited", ignoreCase = true)) -paise else paise,
                occurredAt = SmsDates.dateTime(dateTime, "dd-MM-yyyy HH:mm:ss"),
                // "by Mob Bk" is the channel (mobile banking), not who paid. No counterparty here.
                account = account, counterparty = null, ref = ref, balancePaise = toPaise(balance),
            )
        }
        return null
    }

    private companion object {
        // A/c *0125 Credited for Rs:716.00 on 07-12-2026 08:33:49 by Mob Bk ref no 634143420000 Avl Bal Rs:2867.23.
        val TRANSACTION = Regex(
            """A/c ([*X\d]+) (Credited|Debited) for Rs:?\s*$AMOUNT on (\d{2}-\d{2}-\d{4} \d{2}:\d{2}:\d{2}) by .+? ref no (\d+) Avl Bal Rs:?\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
        val AUTOPAY_SCHEDULED = Regex("""AutoPay .+ is scheduled on""", RegexOption.IGNORE_CASE)
    }
}
