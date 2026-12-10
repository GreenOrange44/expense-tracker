package dev.swayam.expensetracker.ingestion

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

/** The catch-up scan window: where SmsBackfillWorker starts reading the inbox. */
class ScanWindowTest {
    private val now = Instant.parse("2026-12-10T15:00:00Z")

    @Test fun `nothing stored yet - full year of history`() =
        assertEquals(now.minus(Duration.ofDays(365)), SmsBackfillWorker.scanFrom(null, now))

    @Test fun `resumes one day before the newest stored SMS`() {
        val latest = now.minus(Duration.ofDays(3))
        assertEquals(latest.minus(Duration.ofDays(1)), SmsBackfillWorker.scanFrom(latest.toEpochMilli(), now))
    }

    @Test fun `a long gap is still covered, however long it was`() {
        val latest = now.minus(Duration.ofDays(40)) // app force-stopped for 40 days
        assertEquals(latest.minus(Duration.ofDays(1)), SmsBackfillWorker.scanFrom(latest.toEpochMilli(), now))
    }

    @Test fun `never reaches back more than a year`() {
        val latest = now.minus(Duration.ofDays(500))
        assertEquals(now.minus(Duration.ofDays(365)), SmsBackfillWorker.scanFrom(latest.toEpochMilli(), now))
    }
}
