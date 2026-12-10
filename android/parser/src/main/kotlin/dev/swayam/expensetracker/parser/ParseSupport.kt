package dev.swayam.expensetracker.parser

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/** Regex fragment for an amount like "2400.00", "4,000.00" or "51". */
internal const val AMOUNT = """([\d,]+(?:\.\d{1,2})?)"""

internal fun toPaise(amount: String): Long =
    BigDecimal(amount.replace(",", "")).movePointRight(2).longValueExact()

/** "KOMMURI  BHUPATHI" → "KOMMURI BHUPATHI": banks pad names with extra spaces. */
internal fun cleanName(raw: String): String = raw.replace(Regex("\\s+"), " ").trim()

/** "XXXXX140579" → "0579", "*5352" → "5352". */
internal fun last4(raw: String): String = raw.filter(Char::isDigit).takeLast(4)

internal object Senders {
    /**
     * Banks send from alphanumeric headers ("VM-HDFCBK"). A normal phone number can't
     * send from one, so an SMS from "+9198…" that merely *contains* "HDFC Bank" is
     * ignored. Otherwise anyone could add fake transactions by texting you.
     */
    fun isBusinessSender(origin: String): Boolean = origin.any { it.isLetter() }
}

internal object SmsDates {
    /** Indian banks write dates in IST. */
    val IST: ZoneId = ZoneId.of("Asia/Kolkata")

    private fun formatter(pattern: String): DateTimeFormatter =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.ENGLISH)

    fun date(text: String, pattern: String): LocalDate = LocalDate.parse(text, formatter(pattern))

    fun dateTime(text: String, pattern: String): Instant =
        LocalDateTime.parse(text, formatter(pattern)).atZone(IST).toInstant()

    /**
     * Many SMS give only a date. The SMS timestamp (receivedAt) has the real time, so
     * use it when it's on the same day. If the SMS arrived on a later day (phone was
     * off), trust the date in the text and use midday, so the transaction lands on the
     * right day.
     */
    fun resolve(date: LocalDate, receivedAt: Instant): Instant =
        if (receivedAt.atZone(IST).toLocalDate() == date) receivedAt
        else date.atTime(12, 0).atZone(IST).toInstant()
}

/** Shared behaviour for bank SMS parsers. Each bank only lists its formats. */
abstract class BankSmsParser(
    final override val bank: String,
    /** Text every genuine SMS from this bank contains, e.g. "HDFC Bank". */
    private val signature: String,
) : MessageParser {

    /**
     * The privacy filter: only messages this returns true for are ever written to disk.
     * OTPs come from the bank too, but are useless to us and sensitive, so they're refused here
     * rather than stored and ignored later. (Transaction SMS that merely say "Never share OTP"
     * still pass, because they also say money moved.)
     */
    final override fun canParse(origin: String, body: String): Boolean =
        Senders.isBusinessSender(origin) && body.contains(signature, ignoreCase = true) && !isOtp(body)

    private fun isOtp(text: String) =
        Regex("""\bOTP\b""").containsMatchIn(text) && !MONEY_MOVED.containsMatchIn(text)

    final override fun parse(origin: String, body: String, receivedAt: Instant): ParseResult {
        val text = body.replace("\r\n", "\n")
        if (isOtp(text)) return ParseResult.Ignored("OTP message") // defence in depth
        return try {
            parseKnownFormats(text, receivedAt) ?: unknownFormat(text)
        } catch (e: RuntimeException) {
            // A regex matched but a date/amount inside it didn't parse: still a bug to look at.
            ParseResult.Failed("${e::class.simpleName}: ${e.message}")
        }
    }

    /** Return null if no known format matches. */
    protected abstract fun parseKnownFormats(text: String, receivedAt: Instant): ParseResult?

    /**
     * When the code can't be sure, it says so (architecture §3.2). A message that mentions
     * money moving but matches no format is Failed, so it shows up in the app for a parser
     * fix. Anything else (promotions, notices) is Ignored.
     */
    private fun unknownFormat(text: String): ParseResult =
        if (MONEY_MOVED.containsMatchIn(text)) ParseResult.Failed("Unrecognised $bank transaction format")
        else ParseResult.Ignored("Not a transaction")

    protected fun parsed(
        amountPaise: Long, occurredAt: Instant, account: String, counterparty: String?,
        ref: String?, balancePaise: Long?,
    ) = ParseResult.Parsed(
        ParsedTransaction(bank, amountPaise, occurredAt, last4(account), counterparty, ref, balancePaise)
    )

    private companion object {
        val MONEY_MOVED = Regex("""\b(debited|credited|sent|deposited|withdrawn|spent)\b""", RegexOption.IGNORE_CASE)
    }
}
