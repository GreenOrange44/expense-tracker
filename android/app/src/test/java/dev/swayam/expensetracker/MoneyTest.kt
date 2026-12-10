package dev.swayam.expensetracker

import dev.swayam.expensetracker.core.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// Runs on your laptop's JVM, no emulator: `./gradlew :app:testDebugUnitTest`
class MoneyTest {
    @Test fun `whole rupees`() = assertEquals(12000L, Money.parseToPaise("120"))
    @Test fun `one decimal`() = assertEquals(12050L, Money.parseToPaise("120.5"))
    @Test fun `surrounding spaces are fine`() = assertEquals(12050L, Money.parseToPaise(" 120.50 "))
    @Test fun `international grouping`() = assertEquals(120050L, Money.parseToPaise("1,200.50"))
    @Test fun `indian grouping`() = assertEquals(12345678L, Money.parseToPaise("1,23,456.78"))
    @Test fun `indian grouping, crore`() = assertEquals(1234567800L, Money.parseToPaise("1,23,45,678"))
    @Test fun `three decimals rejected`() = assertNull(Money.parseToPaise("1.005"))
    @Test fun `zero rejected`() = assertNull(Money.parseToPaise("0"))
    @Test fun `zero with decimals rejected`() = assertNull(Money.parseToPaise("0.00"))
    @Test fun `negative rejected`() = assertNull(Money.parseToPaise("-5"))
    @Test fun `garbage rejected`() = assertNull(Money.parseToPaise("12abc"))
    @Test fun `float trap avoided`() = assertEquals(30L, Money.parseToPaise("0.30")) // 0.1+0.2 != 0.3 in floats

    // Test run 2026-12-10, ISS-03: these used to be accepted with surprising values.
    @Test fun `comma as decimal point rejected, not read as 12050`() = assertNull(Money.parseToPaise("120,50"))
    @Test fun `random commas rejected`() = assertNull(Money.parseToPaise("1,2,3"))
    @Test fun `misplaced grouping rejected`() = assertNull(Money.parseToPaise("12,00"))
    @Test fun `exponent rejected`() = assertNull(Money.parseToPaise("1e3"))
    @Test fun `negative exponent rejected`() = assertNull(Money.parseToPaise("1E-2"))
    @Test fun `plus sign rejected`() = assertNull(Money.parseToPaise("+5"))
    @Test fun `rupee sign rejected`() = assertNull(Money.parseToPaise("₹100"))
    @Test fun `lone dot rejected`() = assertNull(Money.parseToPaise("."))
    @Test fun `leading zeros are harmless`() = assertEquals(500L, Money.parseToPaise("0005"))

    // ISS-02: a near-Long.MAX amount made SUM() overflow and crash every launch.
    @Test fun `maximum accepted`() = assertEquals(Money.MAX_PAISE, Money.parseToPaise("1000000000"))
    @Test fun `one paisa over the maximum rejected`() = assertNull(Money.parseToPaise("1000000000.01"))
    @Test fun `overflow amount rejected`() = assertNull(Money.parseToPaise("92233720368547758.07"))
    @Test fun `absurdly long input rejected`() = assertNull(Money.parseToPaise("9".repeat(400)))

    // No test for Money.format here, on purpose: the laptop JVM's NumberFormat can't do Indian
    // grouping (it prints ₹123,456.78), while Android's ICU-based one prints ₹1,23,456.78.
    // A JVM test would check the wrong implementation. Formatting is checked on the emulator
    // (test plan case I6).
}
