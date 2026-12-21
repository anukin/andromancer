package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek.MONDAY
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class FormCommandStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val inventory = parseForm(
        "Stock|log|item:text,units:whole,price:decimal|product(units,price)|unique(item) adjust(units)"
    )

    private fun AppStore.submit(text: String): String {
        val request = requireNotNull(parseCommand(text))
        val target = resolveTargets(request, registry(), null).single()
        return runCommand(target, request).message
    }

    @Test fun conversationalWritesUseUiRulesAndRejectOldRevisions() {
        val name = "form-actions-${System.nanoTime()}.db"
        val original = AppStore(context, name).use { db ->
            val app = db.create(inventory)
            assertEquals("Added entry · 1", db.submit("Add to Stock: item=Box,units=3,price=10"))
            db.submit("Add to Stock: item=Pen,units=1,price=2")
            assertEquals("Box · 0.00 in stock", db.submit("Sell 3 of Box from Stock"))
            assertEquals("Box · 2.00 in stock", db.submit("Receive 2 of Box into Stock"))
            val result = db.get(app.id)
            for (bad in listOf("Sell 3 of Box from Stock", "Receive 1 of Missing into Stock",
                "Add to Stock: item=box,units=4,price=10", "Add to Stock: item=Paper,units=2.5,price=3")) {
                assertThrows(IllegalArgumentException::class.java) { db.submit(bad) }
                assertEquals(result, db.get(app.id))
            }
            result
        }
        AppStore(context, name).use { db ->
            assertEquals(original, db.get(original.id))
            assertEquals(listOf("2.00", "1.00"), original.data.records.map { it.getValue("units") })
            val target = db.registry().single()
            val edited = db.edit(original.id, 1, inventory.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) {
                db.runCommand(target, requireNotNull(parseCommand("Sell 1 of Box from Stock")))
            }
            assertEquals(edited, db.get(original.id))
        }
    }

    @Test fun approvedFieldSurvivesReopenAndUsesCurrentRowsWithoutExposingTheirNames() {
        val prefs = context.getSharedPreferences("form-totals-${System.nanoTime()}", Context.MODE_PRIVATE)
        var alarm: Long? = null
        fun schedules() = ScheduleStore(prefs, { alarm = it }, {})
        val now = ZonedDateTime.parse("2026-03-07T09:00:00Z")
        AppStore(context, null).use { db ->
            val app = db.create(inventory)
            db.submit("Add to Stock: item=Box,units=3,price=10")
            val plan = planSchedule("Every day at 18:00 show total units in Stock", db.registry(), MONDAY, now)
            schedules().add(plan, db, now.toInstant().toEpochMilli())
            assertEquals(plan.due, alarm)
            db.submit("Receive 4 of Box into Stock")
            val original = db.get(app.id)
            schedules().deliver(db, plan.due)
            val report = schedules().describe()
            assertTrue(report.contains("Total units"))
            assertTrue(report.contains("Total · 7.00"))
            assertFalse(report.contains("Box"))
            assertFalse(report.contains("10.00"))
            assertEquals(original, db.get(app.id))
            val edited = db.edit(app.id, 1, inventory.copy(layout = "compact"))
            schedules().deliver(db, requireNotNull(alarm))
            assertNull(alarm)
            assertTrue(schedules().describe().contains("Blocked"))
            assertEquals(edited, db.get(app.id))
        }
    }
}
