package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class CalendarIdentityTest {
    @Test fun allowingMoreThanOnePerDayNeverAddsAOnePerDayLimit() {
        val original = "Diary|calendar|day:date,note:text|count()|-"
        val task = "Calendar for my notes. Allow more than one entry per day."
        val design = compileForm(task, original).design
        assertEquals(original, formLine(design))
        val app = SavedApp(1, 1, design, AppData())
        val first = AppCall(1, 1, "insert", mapOf("day" to "2028-02-29", "note" to "Delivery"))
        val saved = app.copy(data = executeAction(app, first).data)
        assertEquals(2, executeAction(saved, first).data.records.size)
    }

    @Test fun anExplicitPerDriverLimitKeepsOtherDriversAvailable() {
        val line = "Deliveries|calendar|driver:text,day:date|count()|unique(driver,day)"
        val task = "Delivery calendar. Record only one entry per day for each driver."
        val design = compileForm(task, line).design
        verifyBusinessScenario("deliveries", design)
    }

    @Test fun aDailyEventLimitAlsoWorksWithoutALabelOrWithAPluralHeading() {
        val daily = "Dates|calendar|day:date|count()|-"
        val events = "Events|calendar|day:date,name:text|count()|-"
        val namedRequest = "Calendar of events. Allow just one event per day."
        // A request for events still needs a label. A date-only check-in does not.
        assertThrows(IllegalArgumentException::class.java) { compileForm(namedRequest, daily) }
        for ((task, line) in listOf(namedRequest to events, "Check-in calendar. One entry per day." to daily)) {
            val result = compileForm(task, line)
            assertEquals(listOf("day"), result.design.form!!.unique)
        }
    }

    @Test fun onlyOneEntryPerDayDoesNotTurnIntoOnePerLabel() {
        val line = "Diary|calendar|day:date,note:text|count()|unique(day)"
        val task = "Make a calendar for only one entry per day."
        val result = compileForm(task, line)
        assertTrue(result.changes.isEmpty())
        assertEquals(listOf("day"), result.design.form!!.unique)
        for (rule in listOf("unique(day)", "unique(note,day)", "-")) {
            val draft = line.substringBeforeLast("|") + "|" + rule
            val design = compileForm(task, draft).design
            val app = SavedApp(1, 1, design, AppData())
            val first = AppCall(1, 1, "insert", mapOf("day" to "2028-02-29", "note" to "A"))
            val saved = app.copy(data = executeAction(app, first).data)
            val second = first.copy(arguments = first.arguments + ("note" to "B"))
            assertThrows(IllegalArgumentException::class.java) { executeAction(saved, second) }
            assertEquals(2, executeAction(saved, second.copy(arguments = second.arguments +
                ("day" to "2028-03-01"))).data.records.size)
        }
        val perDriver = compileForm("Monthly calendar with each driver booked only once per day",
            "Bookings|calendar|day:date,driver:text|count()|unique(day)").design
        verifyBusinessScenario("deliveries", perDriver)
    }
}
