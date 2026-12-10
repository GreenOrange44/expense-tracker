package dev.swayam.expensetracker.parser

import java.time.Instant

/** IDFC FIRST Bank. Four formats seen; two of them have no reference number. */
class IdfcParser : BankSmsParser(bank = "idfc", signature = "IDFC FIRST Bank") {
    override val version = 1

    override fun parseKnownFormats(text: String, receivedAt: Instant): ParseResult? {
        UPI_DEBIT.find(text)?.destructured?.let { (account, amount, date, to, ref, balance) ->
            return parsed(
                amountPaise = -toPaise(amount),
                occurredAt = SmsDates.resolve(SmsDates.date(date, "dd/MM/yy"), receivedAt),
                account = account, counterparty = cleanName(to), ref = ref, balancePaise = toPaise(balance),
            )
        }
        INTEREST.find(text)?.destructured?.let { (amount, account, date, balance) ->
            return parsed(
                amountPaise = toPaise(amount),
                occurredAt = SmsDates.resolve(SmsDates.date(date, "dd/MM/yy"), receivedAt),
                account = account, counterparty = "Interest", ref = null, balancePaise = toPaise(balance),
            )
        }
        PLAIN_DEBIT.find(text)?.destructured?.let { (account, amount, dateTime, balance) ->
            return parsed(
                amountPaise = -toPaise(amount),
                occurredAt = SmsDates.dateTime(dateTime, "dd/MM/yy HH:mm"),
                account = account, counterparty = null, ref = null, balancePaise = toPaise(balance),
            )
        }
        PLAIN_CREDIT.find(text)?.destructured?.let { (account, amount, dateTime, balance) ->
            return parsed(
                amountPaise = toPaise(amount),
                occurredAt = SmsDates.dateTime(dateTime, "dd/MM/yy HH:mm"),
                account = account, counterparty = null, ref = null, balancePaise = toPaise(balance),
            )
        }
        return null
    }

    private companion object {
        // Your A/c XX0579 debited by Rs. 100.00 on 28/07/26; NAME credited. RRN 802916528000. Available balance Rs. 9,141.55.
        val UPI_DEBIT = Regex(
            """A/c ([*X\d]+) debited by Rs\.?\s*$AMOUNT on (\d{2}/\d{2}/\d{2}); (.+?) credited\. RRN (\d+)\. Available balance Rs\.?\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
        // Monthly interest of INR.51.00 earned on your Savings A/c XX0579 has been credited to your A/C on 31/07/26. New bal: INR.12,192.55.
        val INTEREST = Regex(
            """interest of INR\.?\s*$AMOUNT earned on your Savings A/c ([*X\d]+) has been credited to your A/C on (\d{2}/\d{2}/\d{2})\. New bal:\s*INR\.?\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
        // Your A/C XXXXX140579 is debited by INR 300.00 on 20/09/25 08:09. New Bal :INR 5,224.17.
        val PLAIN_DEBIT = Regex(
            """A/C ([*X\d]+) is debited by INR\s*$AMOUNT on (\d{2}/\d{2}/\d{2} \d{2}:\d{2})\. New Bal\s*:\s*INR\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
        // Your A/C XXXXX140579 is credited with INR 4,000.00 on 30/07/26 09:11. Your new balance is INR 13,141.55.
        val PLAIN_CREDIT = Regex(
            """A/C ([*X\d]+) is credited with INR\s*$AMOUNT on (\d{2}/\d{2}/\d{2} \d{2}:\d{2})\. Your new balance is INR\s*$AMOUNT""",
            RegexOption.IGNORE_CASE,
        )
    }
}
