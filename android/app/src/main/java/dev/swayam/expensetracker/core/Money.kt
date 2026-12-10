package dev.swayam.expensetracker.core

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

/** All money is Long paise (schema §2). Convert only at the edges: user input and display. */
object Money {

    /**
     * The largest single amount the app accepts: ₹100 crore. Why have a limit at all: totals
     * are SUM(amount_paise) in SQLite, and SQLite throws "integer overflow" instead of
     * wrapping. One near-Long.MAX amount made every launch crash (test run ISS-02).
     * At ₹100 crore per row, it would take ~90 million rows to overflow a sum.
     */
    const val MAX_PAISE: Long = 100_00_00_000_00L // ₹1,00,00,00,000.00

    /** 123450 → "₹1,234.50" (Indian digit grouping, e.g. ₹1,23,456.00). */
    fun format(paise: Long): String =
        // NumberFormat isn't thread-safe, so create one per call instead of sharing.
        NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN")).format(BigDecimal.valueOf(paise, 2))

    /**
     * Plain digits with up to 2 decimals: "120", "120.5", "1200.50".
     * Note `.` is the ONLY decimal separator we accept.
     */
    private val PLAIN = Regex("""\d+(\.\d{1,2})?""")

    /**
     * Digits grouped with commas, and the groups have to be real groupings:
     * Indian "1,23,456.50" (pairs, then a final 3) or international "123,456.50" (threes).
     * This is what rejects "120,50": a comma followed by 2 digits at the end isn't a grouping,
     * it's someone using a comma as the decimal point, and stripping it gave ₹12,050 (ISS-03).
     */
    private val GROUPED = Regex("""\d{1,3}((,\d{2})*,\d{3}|(,\d{3})+)(\.\d{1,2})?""")

    /**
     * "120", "120.5", "1,200.50", "1,23,456" → paise. Returns null for anything else:
     * ambiguous commas ("120,50", "1,2,3"), exponents ("1e3"), signs ("+5", "-5"), zero,
     * more than 2 decimals, or more than [MAX_PAISE].
     * The sign is NOT taken from user input: the expense/income choice decides it.
     */
    fun parseToPaise(input: String): Long? {
        val text = input.trim()
        if (!PLAIN.matches(text) && !GROUPED.matches(text)) return null
        // After the regex, only digits, commas and one dot are left, so BigDecimal can't
        // see an exponent or a sign.
        val value = BigDecimal(text.replace(",", ""))
        if (value.signum() <= 0) return null
        if (value > BigDecimal.valueOf(MAX_PAISE, 2)) return null
        return value.movePointRight(2).longValueExact()
    }
}
