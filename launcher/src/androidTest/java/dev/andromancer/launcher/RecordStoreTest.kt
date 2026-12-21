package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RecordStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val expenses = localDefinition("Make an expense tracker")
    private val reading = localDefinition("Make a reading log")
    private val row = mapOf("amount" to "45.00", "category" to "Groceries", "date" to "2026-12-01")

    @Test fun migrateVersionOneAndReopenWithBothDataShapes() {
        val name = "upgrade-${System.nanoTime()}.db"
        val list = localDefinition("Make a list")
        val counter = localDefinition("Make a counter")
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE apps (id INTEGER PRIMARY KEY, count INTEGER NOT NULL
                CHECK (count BETWEEN 0 AND 2147483647), items TEXT NOT NULL)""")
            old.execSQL("""CREATE TABLE revisions (app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL CHECK (revision BETWEEN 1 AND 2147483647),
                definition TEXT NOT NULL, PRIMARY KEY (app_id, revision))""")
            old.execSQL("""INSERT INTO apps VALUES (1, 0, '["Tea"]'), (2, 9, '[]')""")
            old.execSQL("INSERT INTO revisions VALUES (1, 1, ?), (1, 2, ?), (2, 1, ?)",
                arrayOf(encodeDefinition(list), encodeDefinition(list.copy(layout = "compact")), encodeDefinition(counter)))
            old.version = 1
        }
        val tracker = AppStore(context, name).use { db ->
            assertEquals(6, db.writableDatabase.version)
            assertEquals(listOf(2, 1), db.history(1))
            assertEquals(listOf("Tea"), db.restore(1, 2, 1).data.items)
            assertEquals(10, db.act(2, 1, "increment").data.count)
            val app = db.create(expenses)
            db.act(AppCall(app.id, 1, "insert", row))
        }
        AppStore(context, name).use { db ->
            assertEquals(tracker, db.get(tracker.id))
            assertEquals(listOf(row), db.get(tracker.id).data.records)
            assertEquals(listOf("Tea"), db.get(1).data.items)
            assertEquals(listOf(3, 2, 1), db.history(1))
            assertEquals(10, db.get(2).data.count)
        }
    }

    @Test fun aggregateIsScopedAndRestoringLayoutRetainsLatestRows() = AppStore(context, null).use { db ->
        val app = db.create(expenses)
        val other = db.create(expenses)
        val call = AppCall(app.id, 1, "insert", row)
        assertEquals(ActionResult.Rows(listOf(row)), db.invoke(call))
        val compact = db.edit(app.id, 1, expenses.copy(layout = "compact"))
        assertThrows(IllegalArgumentException::class.java) { db.invoke(call) }
        assertThrows(IllegalArgumentException::class.java) { db.edit(app.id, 2, reading) }
        assertThrows(IllegalArgumentException::class.java) { db.invoke(call.copy(revision = 2, arguments = row - "date")) }
        assertEquals(compact, db.get(app.id))
        db.invoke(call.copy(revision = 2, arguments = row + ("amount" to "12")))
        assertEquals(2, db.restore(app.id, 2, 1).data.records.size)
        val sum = AppCall(app.id, 3, "sum", mapOf("field" to "amount", "eq.category" to "groceries"))
        assertEquals(ActionResult.Sum("amount", "57.00"), db.invoke(sum))
        assertEquals(ActionResult.Sum("amount", "0.00"), db.invoke(sum.copy(id = other.id, revision = 1)))
        assertEquals(other, db.get(other.id))
    }

    @Test fun incompatibleStoredDesignCannotChangeRecords() = AppStore(context, null).use { db ->
        val id = db.create(expenses).id
        db.invoke(AppCall(id, 1, "insert", row))
        val compact = db.edit(id, 1, expenses.copy(layout = "compact"))
        db.writableDatabase.execSQL("UPDATE revisions SET definition=? WHERE app_id=? AND revision=1",
            arrayOf<Any>(encodeDefinition(reading), id))
        assertThrows(IllegalArgumentException::class.java) { db.restore(id, 2, 1) }
        assertEquals(compact, db.get(id))
        assertEquals(listOf(2, 1), db.history(id))
    }
}
