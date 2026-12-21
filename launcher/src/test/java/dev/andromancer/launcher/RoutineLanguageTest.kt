package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class RoutineLanguageTest {
    @Test fun recognizesManageAndSupportedDailyWeeklyReports() {
        assertEquals(RoutineCommand.Manage, routineCommand("Show routines"))
        assertEquals(RoutineCommand.Manage, routineCommand("Manage routines?"))
        assertEquals(RoutineCommand.Schedule(RoutineTime(1080), true, true),
            routineCommand("Every evening show tomorrow’s appointments and unpaid invoices"))
        assertEquals(RoutineCommand.Schedule(RoutineTime(1050), true, false),
            routineCommand("Every day at 17:30 show tomorrow's appointments"))
        assertEquals(RoutineCommand.Schedule(RoutineTime(960, DayOfWeek.FRIDAY), false, true),
            routineCommand("Every Friday at 4 pm show unpaid invoices"))
        assertEquals(RoutineCommand.Schedule(RoutineTime(1080), true, true),
            routineCommand("Every day at 6 pm show tomorrow's appointments and unpaid invoices"))
    }

    @Test fun recurrenceIsStrictAndUsesLocalWallTime() {
        val zone = ZoneId.of("America/Vancouver")
        val daily = RoutineTime(1080)
        val after = ZonedDateTime.of(2026, 6, 1, 18, 0, 0, 0, zone)
        assertEquals(ZonedDateTime.of(2026, 6, 2, 18, 0, 0, 0, zone), daily.next(after))
        assertEquals("Every day at 18:00", daily.label())
        assertEquals("Every Friday at 16:00", RoutineTime(960, DayOfWeek.FRIDAY).label())

        // 02:30 is skipped; Java's local-time resolution advances it to 03:30.
        val gap = RoutineTime(150, DayOfWeek.SUNDAY)
        val beforeGap = ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, zone)
        val shifted = gap.next(beforeGap)
        assertEquals(3, shifted.hour)
        assertEquals(30, shifted.minute)
        assertEquals(0, shifted.second)

        // The duplicated 01:30 occurs once, at the earlier offset (-07:00).
        val overlap = RoutineTime(90, DayOfWeek.SUNDAY).next(
            ZonedDateTime.of(2026, 11, 1, 0, 0, 0, 0, zone))
        assertEquals(Instant.parse("2026-11-01T08:30:00Z"), overlap.toInstant())
        assertEquals(0, overlap.second)
        assertEquals(0, overlap.nano)
    }

    @Test fun rejectsUnsupportedCompoundAndExternalRoutineRequests() {
        val invalid = listOf(
            "Every day at 5 pm show last week’s appointments",
            "Every Monday show appointments and then charge invoices",
            "Every day at 5 pm send tomorrow's appointments",
            "Every day at 5 pm show appointments and unpaid invoices and email the totals",
            "Every Monday show all records and every client",
            "Every day at 25:90 show unpaid invoices",
            "Every Monday at 4 pm and Tuesday at 5 pm show unpaid invoices",
            "Every day at 5 pm show appointments for Sarah",
            "Schedule a routine to sync appointments online",
        )
        for (text in invalid) assertTrue(text, routineCommand(text) is RoutineCommand.Invalid)
    }

    @Test fun leavesExistingReminderScheduleBookingAndCreationRequestsAlone() {
        for (text in listOf(
            "Remind me every Monday at 09:00 to follow up on unpaid invoices",
            "Every Sunday at 18:00 show my weekly spending",
            "Every day at 09:00 show summary of Dated invoices",
            "Every Sunday at 09:00 read my client list",
            "In 10 minutes read my shopping list",
            "Book a haircut for Sarah at 3 pm",
            "Make a salon booking app",
            "Show schedules",
            "Show unpaid invoices",
        )) assertNull(text, routineCommand(text))
    }
}
