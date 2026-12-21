package dev.andromancer.launcher

import java.time.DayOfWeek.*
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class SchedulesTest {
    private val now = ZonedDateTime.parse("2026-03-07T09:00:00-08:00[America/Vancouver]")
    private val list = registerApp(1, 1, localDefinition("Shopping list"))
    private val expenses = registerApp(2, 1, localDefinition("Expense tracker"))

    @Test fun oneShotAndWeeklyReportsUseTheApprovedDate() {
        val once = planSchedule("in 10 minutes read my shopping list", listOf(list), SUNDAY, now)
        assertEquals(now.plusMinutes(10).toInstant().toEpochMilli(), once.due)
        assertEquals(0L, once.advance(once.due, "Eggs").due)
        val weekly = planSchedule("remind me every sunday evening to review my expenses",
            listOf(expenses), MONDAY, now)
        assertEquals(now.plusDays(1).withHour(18).toInstant().toEpochMilli(), weekly.due)
        assertEquals("2026-03-02", weekly.request().args["from.date"])
        assertEquals("2026-03-08", weekly.request().args["to.date"])
        assertEquals(now.plusDays(8).withHour(18).toInstant().toEpochMilli(),
            weekly.advance(weekly.due, "Total").due)
    }

    @Test fun clockChangesPreserveLocalHourAndMissedReportsDoNotReplay() {
        val plan = planSchedule("every day at 09:00 show my shopping list", listOf(list), MONDAY, now)
        assertEquals(now.plusDays(1).toInstant().toEpochMilli(), plan.due)
        val delayed = now.plusDays(10).plusMinutes(2)
        assertEquals(now.plusDays(11).toInstant().toEpochMilli(),
            plan.advance(delayed.toInstant().toEpochMilli(), "Eggs").due)
    }

    @Test fun rejectsWritesAmbiguousTargetsAndInvalidTimes() {
        for (bad in listOf("in 1 minute add milk to shopping list", "every day at 24:00 read shopping list",
            "in 0 minutes read shopping list", "every monday at 13:00 send my shopping list")) {
            assertThrows(IllegalArgumentException::class.java) { planSchedule(bad, listOf(list), MONDAY, now) }
        }
        val request = "in 5 minutes read my shopping list"
        assertThrows(IllegalArgumentException::class.java) {
            planSchedule(request, listOf(list, list.copy(id = 4)), MONDAY, now)
        }
        val plan = planSchedule(request, listOf(list), MONDAY, now)
        assertThrows(IllegalArgumentException::class.java) { plan.validate(list.copy(revision = 2)) }
        assertThrows(IllegalArgumentException::class.java) { plan.validate(list.copy(id = 2)) }
        assertThrows(IllegalArgumentException::class.java) { plan.copy(report = Report.WEEK).validate(list) }
    }
}
