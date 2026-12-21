package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RelationalStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val expenses = localDefinition("Make an expense tracker")
    private val coffee = mapOf("amount" to "2.50", "category" to "Café", "date" to "2026-03-01")
    private val tea = coffee + mapOf("amount" to "1.00", "category" to "Tea")
    private val entries = listOf(coffee, tea, coffee)

    private fun legacy(second: String = "[]"): String {
        val name = "relational-" + System.nanoTime() + ".db"
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("""CREATE TABLE apps (id INTEGER PRIMARY KEY, count INTEGER NOT NULL,
                items TEXT NOT NULL, records TEXT NOT NULL DEFAULT '[]', budget TEXT)""")
            old.execSQL("""CREATE TABLE revisions (app_id INTEGER NOT NULL REFERENCES apps(id),
                revision INTEGER NOT NULL, definition TEXT NOT NULL, PRIMARY KEY (app_id, revision))""")
            old.execSQL("INSERT INTO apps VALUES (1, 0, '[]', ?, NULL), (2, 0, '[]', ?, NULL)",
                arrayOf(encodeRecords(entries), second))
            old.execSQL("INSERT INTO revisions VALUES (1, 1, ?), (1, 2, ?), (2, 1, ?)",
                arrayOf(encodeDefinition(expenses), encodeDefinition(expenses.copy(layout = "compact")),
                    encodeDefinition(expenses)))
            old.version = 3
        }
        return name
    }

    @Test fun aBadSecondAppRollsBackVersionSchemaAndTheFirstPayload() {
        for (payload in listOf("bad", """[{"amount":"-1","category":"Tea","date":"2026-12-10"}]""")) {
            val name = legacy(payload)
            AppStore(context, name).use { store ->
                assertThrows(IllegalArgumentException::class.java) { store.all() }
            }
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
                assertEquals(3, old.version)
                old.rawQuery("SELECT records FROM apps ORDER BY id", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(encodeRecords(entries), it.getString(0))
                    assertTrue(it.moveToNext())
                    assertEquals(payload, it.getString(0))
                }
                old.rawQuery("SELECT name FROM sqlite_master WHERE name = 'record_rows'", null).use {
                    assertFalse(it.moveToFirst())
                }
            }
        }
    }

    @Test fun aFailedMigrationWriteLeavesEveryPayloadAndVersionAlone() {
        val name = legacy(encodeRecords(listOf(tea)))
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use {
            it.execSQL("""CREATE TRIGGER reject_second BEFORE UPDATE OF records ON apps
                WHEN old.id = 2 BEGIN SELECT RAISE(ABORT, 'second app unavailable'); END""")
        }
        AppStore(context, name).use { store ->
            assertThrows(IllegalStateException::class.java) { store.get(1) }
        }
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            assertEquals(3, old.version)
            old.rawQuery("SELECT records FROM apps ORDER BY id", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(encodeRecords(entries), it.getString(0))
                assertTrue(it.moveToNext())
                assertEquals(encodeRecords(listOf(tea)), it.getString(0))
            }
        }
    }

    @Test fun duplicateRowsAreAddressedByPositionAndOtherRowsAreNeverRewritten() {
        val design = parseForm("Costs|log|amount:decimal,category:text,date:date|sum(amount)|-")
        AppStore(context, null).use { store ->
            val app = store.create(design)
            val db = store.writableDatabase
            store.act(AppCall(app.id, 1, "insert", coffee))
            for (op in listOf("UPDATE", "DELETE")) db.execSQL(
                "CREATE TRIGGER keep_first_$op BEFORE $op ON record_rows WHEN old.id = 1 " +
                    "BEGIN SELECT RAISE(ABORT, 'touched first entry'); END")
            store.act(AppCall(app.id, 1, "insert", coffee))
            val old = coffee.mapKeys { "old." + it.key }
            store.act(AppCall(app.id, 1, "update", old + tea + ("position" to "2")))
            assertEquals(listOf(coffee, tea), store.get(app.id).data.records)
            assertThrows(IllegalArgumentException::class.java) {
                store.act(AppCall(app.id, 1, "delete", old + ("position" to "2")))
            }
            store.act(AppCall(app.id, 1, "delete", tea.mapKeys { "old." + it.key } + ("position" to "2")))
            assertEquals(listOf(coffee), store.get(app.id).data.records)
            db.rawQuery("SELECT id, typeof(number_0), number_0, date_0, text_0 FROM record_rows", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1L, it.getLong(0))
                assertEquals("integer", it.getString(1))
                assertEquals(250L, it.getLong(2))
                assertEquals(coffee.getValue("date"), it.getString(3))
                assertEquals(coffee.getValue("category"), it.getString(4))
                assertFalse(it.moveToNext())
            }
        }
    }

    @Test fun budgetFailureRollsBackTheLineAndItsBudgetChange() {
        val expenses = parseForm("Costs|log|amount:decimal,budget:decimal|remaining(budget,amount)|-")
        AppStore(context, null).use { store ->
            val app = store.create(expenses)
            val before = store.act(AppCall(app.id, 1, "setBudget", mapOf("budget" to "20")))
            store.writableDatabase.execSQL("""CREATE TRIGGER forbid_budget BEFORE UPDATE OF budget ON apps
                BEGIN SELECT RAISE(ABORT, 'budget unavailable'); END""")
            assertThrows(IllegalStateException::class.java) {
                store.act(AppCall(app.id, 1, "insert", mapOf("amount" to "3", "budget" to "30")))
            }
            assertEquals(before, store.get(app.id))
        }
    }

    @Test fun versionThreeKeepsTheStandaloneBudgetEvenIfTheLastEntryHasAnOlderValue() {
        val row = mapOf("amount" to "3.75", "budget" to "10.00")
        val budget = parseForm("Costs|log|amount:decimal,budget:decimal|remaining(budget,amount)|-")
        val name = legacy(encodeRecords(listOf(row)))
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
            old.execSQL("UPDATE revisions SET definition = ? WHERE app_id = 2", arrayOf(encodeDefinition(budget)))
            old.execSQL("UPDATE apps SET budget = '100.00' WHERE id = 2")
        }
        AppStore(context, name).use { store ->
            assertEquals(AppData(records = listOf(row), budget = "100.00"), store.get(2).data)
            val summary = store.invoke(AppCall(2, 1, "summary")) as ActionResult.Items
            assertTrue("Remaining budget · 96.25" in summary.values)
            assertThrows(IllegalArgumentException::class.java) {
                store.invoke(AppCall(2, 1, "total", mapOf("field" to "budget")))
            }
        }
        AppStore(context, name).use { store ->
            assertEquals("100.00", store.get(2).data.budget)
            assertEquals(entries, store.get(1).data.records)
        }
    }

    @Test fun addingAnEntryDoesNotRewriteTheAppJson() {
        AppStore(context, null).use { store ->
            val app = store.create(expenses)
            store.writableDatabase.execSQL("""CREATE TRIGGER forbid_rewrite BEFORE UPDATE OF records ON apps
                BEGIN SELECT RAISE(ABORT, 'legacy JSON rewrite'); END""")
            store.invoke(AppCall(app.id, 1, "insert", coffee))
            assertEquals(listOf(coffee), store.get(app.id).data.records)
        }
    }

    @Test fun upgradeMovesEntriesOutOfTheLegacyFieldWithoutLosingDuplicatesOrOrder() {
        val name = legacy(encodeRecords(listOf(tea)))
        AppStore(context, name).use { store ->
            assertEquals(entries, store.get(1).data.records)
            assertEquals(listOf(2, 1), store.history(1))
            assertEquals(listOf(tea), store.get(2).data.records)
            store.readableDatabase.rawQuery("SELECT records FROM apps ORDER BY id", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("[]", it.getString(0))
                assertTrue(it.moveToNext())
                assertEquals("[]", it.getString(0))
            }
        }
        AppStore(context, name).use { store ->
            assertEquals(entries, store.restore(1, 2, 1).data.records)
            assertEquals(listOf(tea), store.get(2).data.records)
        }
    }
}
