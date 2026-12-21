package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek.MONDAY
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class FormScheduleStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("form-alarms-${System.nanoTime()}", Context.MODE_PRIVATE)
    private var alarm: Long? = null
    private fun reopen() = ScheduleStore(prefs, { alarm = it }, {})

    @Test fun deliveryReadsCurrentTotalsAndStopsAfterRevisionChange() = AppStore(context, null).use { db ->
        val app = db.create(parseForm("Coffee Log|log|shop:text,cost:decimal|sum(cost)|-"))
        val now = ZonedDateTime.parse("2026-05-08T12:00:00Z")
        val plan = planSchedule("Every day at 18:00 show summary of Coffee Log", db.registry(), MONDAY, now)
        reopen().add(plan, db, now.toInstant().toEpochMilli())
        val saved = db.act(AppCall(app.id, 1, "insert", mapOf("shop" to "Kite", "cost" to "12.50")))
        reopen().deliver(db, plan.due)
        val result = reopen().describe()
        assertTrue(result.contains("Entries · 1, Total cost · 12.50"))
        assertFalse(result.contains("Kite"))
        assertEquals(saved, db.get(app.id))

        db.edit(app.id, 1, app.definition.copy(layout = "compact"))
        db.act(AppCall(app.id, 2, "insert", mapOf("shop" to "Lark", "cost" to "11.00")))
        reopen().deliver(db, requireNotNull(alarm))
        val blocked = reopen().describe()
        assertTrue(blocked.contains("Blocked"))
        assertFalse(blocked.contains("23.50"))
        assertNull(alarm)
    }
}
