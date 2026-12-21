package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek.MONDAY
import org.junit.Assert.*
import org.junit.Test

class ScheduleStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("alarms-${System.nanoTime()}", Context.MODE_PRIVATE)
    private var alarm: Long? = null
    private var alerts = 0
    private fun reopen() = ScheduleStore(prefs, { alarm = it }, { alerts++ })

    @Test fun dueWorkUsesFreshDataAndRunsOnlyOnce() = AppStore(context, null).use { db ->
        val app = db.create(localDefinition("shopping list"))
        val plan = planSchedule("in 1 minute read my shopping list", db.registry(), MONDAY)
        val id = reopen().add(plan, db)
        assertEquals(plan.due, alarm)
        reopen().deliver(db, plan.due - 1)
        assertEquals(0, alerts)
        db.act(app.id, 1, "append", "Eggs")
        reopen().deliver(db, plan.due)
        reopen().deliver(db, plan.due)
        assertEquals(1, alerts)
        assertNull(alarm)
        assertTrue(reopen().describe().contains("Eggs"))
        reopen().cancel(id)
        assertFalse(reopen().describe().contains("Eggs"))
        assertEquals(listOf("Eggs"), db.get(app.id).data.items)
    }

    @Test fun staleAndCancelledReportsDoNotReadChangedData() = AppStore(context, null).use { db ->
        val app = db.create(localDefinition("shopping list"))
        val plan = planSchedule("every day at 12:00 read my shopping list", db.registry(), MONDAY)
        val id = reopen().add(plan, db)
        reopen().add(plan, db)
        reopen().cancel(id)
        db.edit(app.id, 1, app.definition.copy(layout = "compact"))
        db.act(app.id, 2, "append", "Private")
        assertThrows(IllegalArgumentException::class.java) { reopen().add(plan, db) }
        reopen().deliver(db, plan.due)
        val status = reopen().describe()
        assertTrue(status.contains("Blocked"))
        assertFalse(status.contains("Private"))
        assertFalse(status.contains("Schedule $id "))
        assertNull(alarm)
    }
}
