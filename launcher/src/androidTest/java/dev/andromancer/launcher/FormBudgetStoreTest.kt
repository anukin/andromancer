package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class FormBudgetStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val expenses = parseForm("Expenses|log|category:text,amount:decimal,budget:decimal|" +
        "sum(amount) remaining(budget,amount)|group(category) positive(amount)")
    private val coffee = mapOf("category" to "Coffee", "amount" to "10.00", "budget" to "100.00")

    private fun target(index: Int, row: Record) =
        row.mapKeys { "old." + it.key } + ("position" to index.toString())

    private fun remaining(db: AppStore, id: Long, amount: String) {
        val result = db.invoke(AppCall(id, 1, "summary")) as ActionResult.Items
        assertTrue("Unexpected summary ${result.values}", "Remaining budget · $amount" in result.values)
    }

    @Test fun budgetPersistsBeforeFirstExpenseAndAfterLastDeletion() {
        val name = "form-budget-${System.nanoTime()}.db"
        val id = AppStore(context, name).use { db ->
            val id = db.create(expenses).id
            db.act(AppCall(id, 1, "setBudget", mapOf("budget" to "125")))
            id
        }
        AppStore(context, name).use { db ->
            assertEquals(AppData(budget = "125.00"), db.get(id).data)
            remaining(db, id, "125.00")
            db.act(AppCall(id, 1, "insert", coffee))
            remaining(db, id, "90.00")
            val second = coffee + mapOf("category" to "Tea", "amount" to "5.00", "budget" to "150.00")
            db.act(AppCall(id, 1, "insert", second))
            remaining(db, id, "135.00")
            db.act(AppCall(id, 1, "delete", target(2, second)))
            remaining(db, id, "140.00")
            db.act(AppCall(id, 1, "setBudget", mapOf("budget" to "200")))
            val changed = coffee + ("amount" to "12.50")
            db.act(AppCall(id, 1, "update", target(1, coffee) + changed))
            assertEquals(listOf(changed), db.get(id).data.records)
            remaining(db, id, "187.50")
            db.act(AppCall(id, 1, "delete", target(1, changed)))
        }
        AppStore(context, name).use { db ->
            assertEquals(AppData(budget = "200.00"), db.get(id).data)
            remaining(db, id, "200.00")
        }
    }

    @Test fun v2UpgradePreservesTheLatestBudgetAndOriginalRows() {
        val name = "form-upgrade-${System.nanoTime()}.db"
        val tea = coffee + mapOf("category" to "Tea", "amount" to "5.00", "budget" to "75.00")
        val rows = listOf(coffee, tea)
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE apps (id INTEGER PRIMARY KEY, count INTEGER NOT NULL,
                items TEXT NOT NULL, records TEXT NOT NULL DEFAULT '[]')""")
            old.execSQL("""CREATE TABLE revisions (app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL, definition TEXT NOT NULL, PRIMARY KEY (app_id, revision))""")
            old.execSQL("INSERT INTO apps VALUES (1, 0, '[]', ?)", arrayOf(encodeRecords(rows)))
            old.execSQL("INSERT INTO revisions VALUES (1, 1, ?)", arrayOf(encodeDefinition(expenses)))
            old.version = 2
        }
        AppStore(context, name).use { db ->
            assertEquals(6, db.writableDatabase.version)
            assertEquals(AppData(records = rows, budget = "75.00"), db.get(1).data)
            remaining(db, 1, "60.00")
            db.act(AppCall(1, 1, "delete", target(2, tea)))
        }
        AppStore(context, name).use { db ->
            assertEquals(AppData(records = listOf(coffee), budget = "75.00"), db.get(1).data)
            remaining(db, 1, "65.00")
        }
    }

    @Test fun budgetRulesApplyToStandaloneChangesAndInserts() = AppStore(context, null).use { db ->
        val fields = "Expenses|log|cap:whole,cost:decimal|"
        assertThrows(IllegalArgumentException::class.java) {
            parseForm(fields + "remaining(cap,cost) remaining(cost,cap)|-")
        }
        val app = db.create(parseForm(fields + "remaining(cap,cost)|positive(cap) positive(cost)"))
        val saved = db.act(AppCall(app.id, 1, "setBudget", mapOf("cap" to "80")))
        assertEquals("80.00", saved.data.budget)
        for (bad in listOf("0", "5.50", "-10", "x")) {
            assertThrows(IllegalArgumentException::class.java) {
                db.act(AppCall(app.id, 1, "setBudget", mapOf("cap" to bad)))
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.act(AppCall(app.id, 1, "insert", mapOf("cap" to bad, "cost" to "5")))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            db.act(AppCall(app.id, 1, "insert", mapOf("cap" to "150", "cost" to "0")))
        }
        assertEquals(saved, db.get(app.id))
    }
}
