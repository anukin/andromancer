package dev.andromancer.launcher

import java.time.DayOfWeek.MONDAY
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class FormSchedulesTest {
    private val now = ZonedDateTime.parse("2026-03-07T09:00:00-08:00[America/Vancouver]")
    private val design = parseForm("Coffee Log|log|shop:text,cost:decimal|sum(cost)|-")
    private val form = registerApp(1L, 1, design)
    private val summary = AppRequest("form", "summary", "Coffee Log")

    @Test fun summaryNamesTheFormEvenWhenItsTitleEndsInList() {
        assertEquals(summary, parseCommand("Please show summary of Coffee Log."))
        assertEquals(summary, parseCommand("Summary of Coffee Log"))
        assertEquals(summary.copy(target = "Coffee List"), parseCommand("Show summary of Coffee List"))
        assertNull(parseCommand("Show summary of"))
        assertTrue(summary.matches(form))
        assertFalse(summary.copy(target = null).matches(form))
        assertFalse(summary.copy(args = mapOf("shop" to "Kite")).matches(form))
        assertFalse(summary.matches(form.copy(kind = "records")))
    }

    @Test fun oneTimeReportKeepsTheRegisteredNameAndFinishes() {
        val plan = planSchedule("In 10 minutes show summary of coffee log", listOf(form), MONDAY, now)
        assertEquals(Report.SUMMARY, plan.report)
        assertEquals(now.plusMinutes(10).toInstant().toEpochMilli(), plan.due)
        assertEquals(summary, plan.validate(form))
        assertEquals(0L, plan.advance(plan.due, "Entries · 0").due)
    }

    @Test fun dailyReportKeepsItsApprovedAppAndLocalTime() {
        val plan = planSchedule("Every day at 18:00 show summary of Coffee Log", listOf(form), MONDAY, now)
        assertEquals(now.withHour(18).toInstant().toEpochMilli(), plan.due)
        val next = plan.advance(plan.due, "Entries · 0")
        assertEquals(now.plusDays(1).withHour(18).toInstant().toEpochMilli(), next.due)
        assertEquals(summary, next.validate(form))
        for (changed in listOf(form.copy(id = 2), form.copy(revision = 2), form.copy(title = "Tea Log"),
            form.copy(actions = emptyList()), form.copy(actions = listOf(ActionSpec("summary", true))))) {
            assertThrows(IllegalArgumentException::class.java) { next.validate(changed) }
        }
    }

    @Test fun schedulingRequiresOneMatchingReadOnlySummary() {
        val command = "in 1 minute summary of Coffee Log"
        assertEquals(summary, planSchedule(command, listOf(form), MONDAY, now).request())
        for (apps in listOf(listOf(form, form.copy(id = 2)), listOf(form.copy(title = "Tea Log")),
            listOf(form.copy(actions = listOf(ActionSpec("summary", true)))),
            listOf(registerApp(2L, 1, parseForm("Coffee Log|timer|60,10"))))) {
            assertThrows(IllegalArgumentException::class.java) { planSchedule(command, apps, MONDAY, now) }
        }
    }
}
