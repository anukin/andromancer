package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ChartPeriodTest {
    private fun period(from: String, to: String) = ChartPeriod.parse("date", from, to)
    private fun change(current: String, previous: String, currentCount: Int = 1, beforeCount: Int = 1) =
        ChartComparison(ChartResult(current, currentCount, emptyList()), ChartResult(previous, beforeCount, emptyList())).change()

    @Test fun completeCalendarMonthsCompareAcrossYearsAndLeapFebruary() {
        val quarter = ChartPeriod.fullMonths("date", LocalDate.of(2028, 4, 18), 3)
        assertEquals(period("2028-01-01", "2028-03-31"), quarter)
        assertEquals(period("2027-10-01", "2027-12-31"), quarter.previous())
        assertEquals(period("2028-02-01", "2028-02-29"), period("2028-03-01", "2028-03-31").previous())
        assertEquals(period("2028-02-29", "2028-02-29"), period("2028-03-01", "2028-03-01").previous())
        assertEquals(period("2027-12-30", "2028-01-01"), period("2028-01-02", "2028-01-04").previous())
    }

    @Test fun rollingThirtyDaysStaysThirtyEvenWhenTodayEndsAShortMonth() {
        val april = ChartPeriod.last30Days("date", LocalDate.of(2028, 4, 30))
        assertEquals("2028-04-01 to 2028-04-30", april.label)
        assertEquals("2028-03-02 to 2028-03-31", april.previous().label)
        assertEquals("2028-03-01 to 2028-03-31", period("2028-04-01", "2028-04-30").previous().label)
    }

    @Test fun invalidBoundariesHaveNoSilentNormalization() {
        for (start in listOf("", "0000-01-01", "2027-02-29", "2028-2-2", "2028-04-31", "2028-06-02")) {
            assertThrows(IllegalArgumentException::class.java) { period(start, "2028-06-01") }
        }
        assertThrows(IllegalArgumentException::class.java) { period("0001-01-01", "0001-01-01").previous() }
        assertThrows(IllegalArgumentException::class.java) { period("2028-03-21", "2028-13-01") }
    }

    @Test fun comparesDisplayedDecimalsAndDoesNotInventPercentagesOrMissingAverages() {
        assertEquals("Up 0.01 (0.3%)", change("4.01", "4.00"))
        assertEquals("Down 0.01 (less than 0.1%)", change("100.00", "100.01"))
        assertEquals("Down 4 (80.0%)", change("1", "5"))
        assertEquals("Up 0.42", change("0.42", "0.00", beforeCount = 0))
        assertEquals("Up 3.00", change("1.00", "-2.00"))
        assertEquals("No matching records in either period", change("0", "0", 0, 0))
        assertEquals("No change", change("8.00", "8.00"))
        assertEquals("Both periods need records to compare this measure", change("—", "2.50", 0))
    }
}
