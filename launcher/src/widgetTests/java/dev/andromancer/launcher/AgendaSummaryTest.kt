package dev.andromancer.launcher

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class AgendaSummaryTest {
    private val late = LocalDateTime.of(2028, 2, 29, 21, 15)

    @Test fun theCurrentMinuteCountsAndMidnightHasItsOwnDate() {
        val summary = AgendaSummary(late, 3, 1275)
        assertEquals("21:15", summary.time)
        assertEquals("Feb 29 · 21:15", summary.asOf)
        assertEquals("None", AgendaSummary(late, 3, null).time)
        val nextDay = AgendaSummary(late.toLocalDate().plusDays(1).atStartOfDay(), 1, 0)
        assertEquals("00:00", nextDay.time)
        assertEquals("Mar 1 · 00:00", nextDay.asOf)
    }

    @Test fun invalidTotalsAndElapsedOrInvalidNextTimesCannotBeDisplayed() {
        assertEquals("None", AgendaSummary(late, 0, null).time)
        assertEquals("23:45", AgendaSummary(late, 2, 1425).time)
        for ((count, minute) in listOf(-1 to null, 0 to 1275, 1 to -1, 2 to 1274, 2 to 1440,
            (BOOK_MAX_VISITS + 1) to 1350)) {
            assertThrows(IllegalArgumentException::class.java) { AgendaSummary(late, count, minute) }
        }
    }
}
