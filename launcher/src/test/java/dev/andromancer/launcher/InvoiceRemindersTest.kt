package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class InvoiceReminderGrammarTest {
    private val source = SavedDesign(24L, 3, parseForm(PAYMENT_INVOICE))

    private fun weekly(whenTo: String, suffix: String = "") =
        parseInvoiceReminder("Remind me $whenTo to follow up on unpaid invoices$suffix") as InvoiceReminderRequest.Weekly

    @Test fun recognizesExactAppNamesAndLeavesExistingMemoryAndSchedulesAlone() {
        assertEquals(InvoiceReminderRequest.Remember("Invoice status"),
            parseInvoiceReminder("Please remember Invoice status as my invoice app."))
        assertEquals(InvoiceReminderRequest.Remember(source.label()),
            parseInvoiceReminder("Remember " + source.label() + " as my invoice app"))
        assertEquals(InvoiceReminderRequest.ShowApp, parseInvoiceReminder("Show my invoice app"))
        assertEquals(InvoiceReminderRequest.Forget, parseInvoiceReminder("Forget my invoice app"))
        assertEquals(InvoiceReminderRequest.ShowReminders, parseInvoiceReminder("Show reminders"))
        assertEquals(InvoiceReminderRequest.Cancel, parseInvoiceReminder("Cancel reminder"))
        for (other in listOf("Remember my default list is Invoice App", "Forget my default list",
            "Show memory", "What do you remember?", "Remember my week starts on Sunday",
            "Every day at 09:00 show summary of Invoice status", "Show schedules", "Cancel schedule 1",
            "In 1 minute read my shopping list", "Remind me every Sunday evening to review my expenses",
            "Show unpaid invoices", "Mark Reed's last invoice as unpaid")) {
            assertNull(other, parseInvoiceReminder(other))
        }
    }

    @Test fun everyWeekdayAndBothClockFormatsProduceAnExplicitLocalPlan() {
        val now = ZonedDateTime.parse("2024-03-05T13:30:00Z")
        for (day in DayOfWeek.values()) {
            val request = weekly("every $day")
            assertNull(request.title)
            assertEquals(day, request.weekday)
            assertEquals(LocalTime.of(9, 0), request.time)
            val plan = request.plan(source, now)
            val due = plan.due.atZone(now.zone)
            assertEquals(day, due.dayOfWeek)
            assertTrue(due.isAfter(now))
            assertEquals(request.time, due.toLocalTime())
            assertTrue(plan.describe().contains("09:00"))
            assertTrue(plan.describe().contains(due.toLocalDate().toString()))
        }
        assertEquals(weekly("every Monday"), weekly("weekly"))
        assertEquals(weekly("every Monday"), weekly("every week"))
        assertEquals("Invoice status", weekly("every Monday", " in Invoice status").title)
        assertEquals(source.label(), weekly("every Monday", " in " + source.label()).title)
        assertEquals(LocalTime.MIDNIGHT, weekly("every Sunday at 12 AM").time)
        assertEquals(LocalTime.NOON, weekly("every Sunday at 12:00pm").time)
        assertEquals(LocalTime.of(19, 45), weekly("every Saturday at 7:45 PM").time)
        assertEquals(LocalTime.of(23, 59), weekly("every Saturday at 23:59").time)
    }

    @Test fun springGapAndFallOverlapRunOnceAndRecoverTheChosenWallTime() {
        val spring = weekly("every Sunday at 02:30")
        val before = ZonedDateTime.parse("2024-03-09T12:00:00-05:00[America/New_York]")
        val first = spring.plan(source, before)
        assertEquals(Instant.parse("2024-03-10T07:30:00Z"), first.due)
        assertEquals(Instant.parse("2024-03-17T06:30:00Z"), spring.plan(source, first.due.atZone(first.zone)).due)
        val fall = weekly("every Sunday at 01:30")
        val overlap = ZonedDateTime.parse("2024-11-03T00:15:00-04:00[America/New_York]")
        assertEquals(Instant.parse("2024-11-03T05:30:00Z"), fall.plan(source, overlap).due)
        val secondHour = Instant.parse("2024-11-03T06:00:00Z").atZone(overlap.zone)
        assertEquals(Instant.parse("2024-11-10T06:30:00Z"), fall.plan(source, secondHour).due)
    }

    @Test fun unsupportedTimesAndCompoundRequestsNeverTurnIntoAWeeklyPlan() {
        for (bad in listOf("every weekday", "every day", "every Monday at 24:00", "every Monday at 22:60",
            "every Monday at 9", "every Monday at 13 PM", "every Monday at 00:30 am", "every other Monday")) {
            assertThrows(IllegalArgumentException::class.java) { weekly(bad) }
        }
        for (bad in listOf(" and send emails", " in ", " in Customer|Form", " in \"Customer\"",
            " in Ledger; delete records")) {
            assertThrows(IllegalArgumentException::class.java) { weekly("every Monday", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseInvoiceReminder("Remember * as my invoice app")
        }
    }
}
