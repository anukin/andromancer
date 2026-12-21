package dev.andromancer.launcher

import java.time.Instant
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class WidgetDeadlineTest {
    @Test fun theCurrentBookedMinuteExpiresAtTheStartOfTheNextMinute() {
        val now = ZonedDateTime.parse("2026-12-16T19:45:59.999Z")

        assertEquals(Instant.parse("2026-12-16T19:46:00Z"), widgetDeadline(now, 19 * 60 + 45))
    }

    @Test fun noNextBookingRefreshesAtLocalMidnight() {
        val now = ZonedDateTime.parse("2024-02-29T21:15:00-08:00[America/Los_Angeles]")

        assertEquals(Instant.parse("2024-03-01T08:00:00Z"), widgetDeadline(now, null))
    }

    @Test fun theLastMinuteExpiresAtLocalMidnightInANonHourOffset() {
        val now = ZonedDateTime.parse("2026-12-31T23:59:59+05:45[Asia/Kathmandu]")

        assertEquals(Instant.parse("2026-12-31T18:15:00Z"), widgetDeadline(now, 1439))
    }

    @Test fun fallBackRefreshesEvenWhenThereIsNoNextBooking() {
        val now = ZonedDateTime.parse("2020-11-01T01:59:59-07:00[America/Los_Angeles]")
        val transition = Instant.parse("2020-11-01T09:00:00Z")

        assertEquals(transition, widgetDeadline(now, null))
        assertEquals(transition, widgetDeadline(now, 119))
    }

    @Test fun aBookingInTheSecondOccurrenceExpiresWithTheNewOffset() {
        val now = ZonedDateTime.parse("2020-11-01T01:45:59-08:00[America/Los_Angeles]")

        assertEquals(Instant.parse("2020-11-01T09:46:00Z"), widgetDeadline(now, 105))
    }

    @Test fun springForwardRefreshesAtTheTransitionWhenTheBookedMinuteIsSkipped() {
        val before = ZonedDateTime.parse("2020-03-08T01:55:00-08:00[America/Los_Angeles]")
        val after = ZonedDateTime.parse("2020-03-08T03:00:00-07:00[America/Los_Angeles]")

        assertEquals(Instant.parse("2020-03-08T10:00:00Z"), widgetDeadline(before, 150))
        assertEquals(Instant.parse("2020-03-09T07:00:00Z"), widgetDeadline(after, null))
    }

    @Test fun noActiveBookCancelsTheRequestAndTheEarliestActiveStartWinsInEitherOrder() {
        val now = ZonedDateTime.parse("2024-07-03T12:15:18Z")
        val local = now.toLocalDateTime()
        val early = AgendaSummary(local, 3, 765)
        val late = AgendaSummary(local, 1, 795)
        val empty = AgendaSummary(local, 0, null)
        val plan = WidgetRefreshPlan(now)
        assertEquals(null, plan.boundary)
        plan.include(empty)
        assertEquals(Instant.parse("2024-07-04T00:00:00Z"), plan.boundary)
        plan.include(late)
        assertEquals(Instant.parse("2024-07-03T13:16:00Z"), plan.boundary)
        plan.include(early)
        assertEquals(Instant.parse("2024-07-03T12:46:00Z"), plan.boundary)
        val reversed = WidgetRefreshPlan(now)
        listOf(early, late, empty).forEach(reversed::include)
        assertEquals(plan.boundary, reversed.boundary)
        assertThrows(IllegalArgumentException::class.java) {
            plan.include(AgendaSummary(local.plusDays(1), 0, null))
        }
    }

    @Test fun elapsedAndOutOfRangeMinutesAreRejected() {
        val now = ZonedDateTime.parse("2026-12-16T19:45:00Z")

        for (minute in listOf(-1, 19 * 60 + 44, 1440)) {
            assertThrows(IllegalArgumentException::class.java) { widgetDeadline(now, minute) }
        }
    }
}
