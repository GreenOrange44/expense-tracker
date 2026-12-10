package dev.swayam.expensetracker.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** ISS-04: the month total has to follow IST month boundaries and roll over at midnight. */
class MonthRangeTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    @Test fun `december in IST starts and ends at IST midnight`() {
        val (from, to) = TransactionRepository.monthRange(YearMonth.of(2026, 12), ist)
        assertEquals(Instant.parse("2026-11-30T18:30:00Z"), from) // 1 Dec 00:00 IST
        assertEquals(Instant.parse("2026-12-31T18:30:00Z"), to)   // 1 Jan 00:00 IST
    }

    @Test fun `two minutes before new year IST, the next check is at midnight`() {
        val now = Instant.parse("2026-12-31T18:28:00Z") // 31 Dec 23:58 IST
        assertEquals(Duration.ofMinutes(1), TransactionRepository.nextCheckDelay(now, ist))
        val thirtySecondsBefore = Instant.parse("2026-12-31T18:29:30Z")
        assertEquals(Duration.ofSeconds(30), TransactionRepository.nextCheckDelay(thirtySecondsBefore, ist))
    }

    @Test fun `mid-month, it still re-checks every minute (clock changes, deep sleep)`() {
        val now = Instant.parse("2026-12-15T06:00:00Z")
        assertEquals(Duration.ofMinutes(1), TransactionRepository.nextCheckDelay(now, ist))
    }

    @Test fun `exactly at the boundary the delay is never zero or negative`() {
        val now = Instant.parse("2026-12-31T18:30:00Z")
        assert(TransactionRepository.nextCheckDelay(now, ist) > Duration.ZERO)
    }
}
