package dev.andromancer.launcher

import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AppointmentDesignTest {
    private val salon = localDefinition(BOOK_EXAMPLE)
    private val spec = requireNotNull(salon.appointments)
    private val day = LocalDate.of(2028, 2, 29)

    @Test fun oneRequestControlsTheBusinessHoursOpeningPageAndSlots() {
        assertEquals(AppointmentSpec(BookingType.SALON, 45), spec)
        assertEquals(spec.copy(opens = 480, closes = 1035),
            localDefinition("Make a salon booking app open 8 am to 5:15pm").appointments)
        val tutor = localDefinition("Tutoring booking manager with 1 hour slots from 08:15 to 20:30. Start with students first. Chart attendance")
        assertEquals(AppointmentSpec(BookingType.TUTOR, 60, 495, 1230, BookPage.PEOPLE, attendance = true),
            tutor.appointments)
        val garage = localDefinition("Build a repair appointment scheduler. Open on reports tomorrow")
        assertEquals("Repair Desk", garage.title)
        assertEquals(BookPage.REPORTS, garage.appointments!!.order().first())
        assertEquals(LocalDate.of(2028, 3, 1), garage.appointments.daysFrom(day))
        assertEquals("Customers", garage.appointments.label(BookPage.PEOPLE))
        assertEquals(tutor, parseDefinition(encodeDefinition(tutor)))
    }

    @Test fun ordinaryCalendarsAndListsRetainTheirExistingRouting() {
        for (text in listOf("A calendar for checking appointments", "Make a calendar for entering appointments as clients walk in",
            "Create a monthly booking calendar", "Appointments|calendar|when:date,name:text|count()|-",
            "Booking list", "Build an expense tracker")) assertFalse(text, isBookingRequest(text))
        assertEquals("list", localDefinition("Booking list").kind)
        assertEquals("records", localDefinition("Make an expense tracker").kind)
    }

    @Test fun invalidHoursExternalActionsAndUnsupportedConstraintsAreRejected() {
        for (bad in listOf("20 minute slots", "0 minute slots", "9 hour slots", "hours 09:12 to 19:00",
            "hours 18:00 to 09:00", "open at 8am", "hours 24:00 to 25:00", "1 appointment per day",
            "send a text to clients", "with reminders", "push notifications", "multi-staff", "online payments",
            "sync appointments", "send SMS", "notify me", "recurring appointments", "email customers",
            "hours 9 to 5", "8am to 5pm and 6pm to 10pm", "two stylists", "1.5 hours", "-15 minutes",
            "15 minutes and 2 hours", "export contacts")) {
            assertThrows(bad, IllegalArgumentException::class.java) { localDefinition("$BOOK_EXAMPLE $bad") }
        }
    }

    @Test fun theDesignHasOneExactWireShapeAndCannotExposeAnotherAppsData() {
        val wire = encodeDefinition(salon)
        assertEquals(salon, parseDefinition(wire))
        for (bad in listOf(wire.replace("\"version\":4", "\"version\":3"),
            wire.replace("\"book\":", "\"book\":\"\", \"book\":"),
            wire.replace("\"permissions\":[]", "\"permissions\":[\"send\"]"),
            wire.replace("SALON", "EXEC"), wire.replace("|45|", "|045|"),
            wire.replace("today", "arbitrary"), wire.replace("revenue", "income"),
            wire.replace("}", ",\"client\":\"Jess\"}"), wire + "{}", wire.replace("\"title\"", "\"name\""))) {
            assertNotEquals(wire, bad)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        }
        val list = localDefinition("Make a shopping list")
        for (bad in listOf(list.copy(appointments = spec), salon.copy(actions = listOf("read")),
            salon.copy(fields = expenseTracker().fields))) {
            assertThrows(IllegalArgumentException::class.java) { validateDefinition(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(salon, list) }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(list, salon) }
        assertThrows(IllegalArgumentException::class.java) { validateDefinition(salon.copy(appointments = spec.copy(opens = 0)), salon) }
        assertThrows(IllegalArgumentException::class.java) { validateData(salon, AppData(items = listOf("not a client"))) }
    }

    @Test fun editsCannotChangeCalendarOwnershipOrIssueOperations() {
        val next = localDefinition("Open on reports", salon)
        assertEquals(BookPage.REPORTS, next.appointments!!.order().first())
        assertEquals(spec.copy(attendance = true), localDefinition("Chart attendance", salon).appointments)
        assertTrue(localDefinition("Open tomorrow", salon).appointments!!.tomorrow)
        assertEquals("Cedar", localDefinition("Rename to Cedar", salon).title)
        assertEquals("compact", localDefinition("Make it compact", salon).layout)
        for (bad in listOf("Use 12 minute slots", "Delete everyone", "Turn it into a list", "Open on reports and email it")) {
            assertThrows(IllegalArgumentException::class.java) { localDefinition(bad, salon) }
        }
    }

    @Test fun aModelCannotTurnABookingIntoACounter() = runBlocking {
        val design = phoneProposal(BOOK_EXAMPLE, null) { error("Unexpected call") }
        assertEquals(salon, design)
        assertEquals("compact", phoneProposal("Make it compact", design) { error("Unexpected edit") }.layout)
    }

    @Test fun allOverlapShapesAndBothSharedEndpointsAreExplicit() {
        val busy = Availability(listOf(BusyTime(9, 600, 645)))
        assertTrue(busy.free(555, 45))
        assertTrue(busy.free(645, 30))
        for ((start, length) in listOf(570 to 45, 630 to 45, 615 to 15, 600 to 45, 555 to 120)) {
            assertFalse(busy.free(start, length))
            assertTrue(busy.free(start, length, 9))
        }
        val choices = busy.times(spec, 45)
        assertEquals(540, choices.first())
        assertEquals(1035, choices.last())
        assertFalse(630 in choices)
        assertTrue(600 in busy.times(spec, 45, 9))
        assertTrue(busy.times(spec, 0).isEmpty())
    }

    @Test fun availabilityDistinguishesPastAndFutureButAllowsRecordingEarlierVisits() {
        val hours = Availability(listOf(BusyTime(9, 600, 645)))
        val agenda = BookDay(BookRows(emptyList(), false), hours, emptySet(), 1, 0)
        val now = day.atTime(9, 20)
        assertEquals("First available at 10:45 · 45 min", agenda.panel(spec, day, now).detail)
        assertEquals("First available at 09:00 · 45 min", agenda.panel(spec, day.plusDays(1), now).detail)
        assertEquals("No 45 min slots left", agenda.panel(spec, day, day.atTime(17, 16)).detail)
        assertTrue(agenda.panel(spec, day.minusDays(1), now).detail.startsWith("Past appointments"))
        assertTrue(540 in hours.times(spec, spec.minutes))
    }

    @Test fun feesAndDurationsAreBoundedAndExact() {
        assertEquals(0L, bookingFee(""))
        assertEquals(5L, bookingFee("0.05"))
        assertEquals(999_999_999L, bookingFee("9999999.99"))
        assertEquals("99999999900.00", bookMoney(999_999_999L * 10_000))
        for (fee in listOf("-3", "5.129", "1e3", "10000000", "3,4")) {
            assertThrows(IllegalArgumentException::class.java) { bookingFee(fee) }
        }
        val slot = BookChange.Slot(null, 1L, day, 540, 45, "Cut", 3456)
        slot.validate(spec)
        slot.copy(start = 1035).validate(spec)
        for (bad in listOf(slot.copy(day = day.withYear(0)), slot.copy(start = 539), slot.copy(start = 1040),
            slot.copy(start = Int.MAX_VALUE), slot.copy(minutes = 0), slot.copy(minutes = 16), slot.copy(cents = -1L),
            slot.copy(person = 0), slot.copy(service = " x"), slot.copy(service = "bad\nname"))) {
            assertThrows(IllegalArgumentException::class.java) { bad.validate(spec) }
        }
        for (time in listOf("8:00", "09:30", "23:45", "24:00")) {
            assertEquals(time.padStart(5, '0'), bookingTime(parseBookingTime(time)))
        }
        for (time in listOf("24:15", "8", "8:60", "35:00")) {
            assertThrows(IllegalArgumentException::class.java) { parseBookingTime(time) }
        }
    }

    @Test fun chartsSplitLeapDayAndSeparateMissedFromCancelledAndScheduled() {
        val result = BookReport(YearMonth.from(day), mapOf(
            1 to VisitTotals(completed = 2, revenue = 5000),
            28 to VisitTotals(booked = 3, missed = 1), 29 to VisitTotals(cancelled = 1, completed = 1, revenue = 555)))
        assertEquals("75% attended", result.total.attendance)
        assertEquals(5555L, result.total.revenue)
        assertEquals(5, result.periods.size)
        assertEquals(29..29, result.periods.last().first)
        assertEquals(555L, result.periods.last().second.revenue)
        assertEquals("No outcomes", VisitTotals(booked = 4).attendance)
    }
}
