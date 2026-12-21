package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EvolutionStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val billing = parseForm(DATED_INVOICE)
    private val request = "Add a payment status to each invoice"
    private val change = requireNotNull(proposeEvolution(request, billing))
    private val line = mapOf("customer" to "Reed", "job" to "Design", "date" to "2026-01-02",
        "quantity" to "2.00", "price" to "10.00")
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun pagedInvoicesKeepAllValuesAndIdsThroughMigrationHistoryAndReopen() {
        val name = "add-status-" + System.nanoTime() + ".db"
        val id = AppStore(context, name).use { store ->
            val app = store.create(billing)
            val other = store.create(billing)
            val untouched = store.act(AppCall(other.id, 1, "insert", line))
            val db = store.writableDatabase
            val columns = RecordColumns(billing.fields)
            db.beginTransaction()
            try {
                repeat(10000) { i -> db.insertRecord(app.id, columns, line + ("job" to "Job $i")) }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            val old = store.get(app.id)
            val changed = store.evolve(old, change)
            assertEquals(old.id, changed.id)
            assertEquals(2, changed.revision)
            assertEquals(10000, changed.entryCount)
            assertEquals(old.overview!!.metrics, changed.overview!!.metrics)
            assertEquals("200000.00", changed.overview.metrics.values.single())
            assertEquals(10000, store.recordPage(changed, filters = mapOf("eq.payment_status" to "unknown")).total)
            val sql = """SELECT COUNT(*) FROM record_rows WHERE app_id = ? AND text_0 = 'Reed'
                AND text_1 = 'Job ' || (id - 2) AND date_0 = '2026-01-02' AND number_0 = 200
                AND number_1 = 1000 AND text_2 = 'Unknown' AND key_2 = 'unknown' AND fold_2 = 'unknown'"""
            db.rawQuery(sql, arrayOf(app.id.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals(10000, it.getInt(0))
            }
            assertEquals(untouched, store.get(other.id))
            assertThrows(IllegalArgumentException::class.java) { store.restore(app.id, 2, 1) }
            assertThrows(IllegalArgumentException::class.java) { store.evolve(old, change) }
            assertEquals(changed, store.get(app.id))
            app.id
        }
        AppStore(context, name).use { store ->
            val current = store.get(id)
            val query = recordQueries(listOf(current.design()),
                RecordIntent(QuestionMeasure.UNPAID, QuestionPeriod.ALL), LocalDate.parse("2026-02-01"),
                DayOfWeek.MONDAY).choices.single()
            assertEquals(Aggregate(0, null), store.answer(RecordPermit(query)))
            assertEquals(listOf(2, 1), store.history(id))
            assertEquals(billing, store.version(id, 1))
            val edited = store.edit(id, 2, current.definition.copy(layout = "compact"))
            assertEquals(10000, edited.entryCount)
            val restored = store.restore(id, 3, 2)
            assertEquals(10000, restored.entryCount)
            assertEquals("Unknown", restored.overview!!.first.rows.first().value["payment_status"])
        }
    }

    @Test fun staleForgedAndLateFailuresLeaveDataAndHistoryIntact() {
        AppStore(context, null).use { store ->
            val app = store.create(billing)
            val first = store.act(AppCall(app.id, 1, "insert", line))
            val next = store.act(AppCall(app.id, 1, "insert", line + ("job" to "Posters")))
            assertThrows(IllegalArgumentException::class.java) { store.evolve(first, change) }
            assertThrows(IllegalArgumentException::class.java) { store.evolve(next, change.copy(defaultValue = "Paid")) }
            assertThrows(IllegalArgumentException::class.java) { store.edit(app.id, 1, change.design) }
            store.writableDatabase.execSQL("""CREATE TRIGGER reject_revision BEFORE INSERT ON revisions
                BEGIN SELECT RAISE(ABORT, 'busy'); END""")
            assertThrows(IllegalStateException::class.java) { store.evolve(next, change) }
            assertEquals(next, store.get(app.id))
            assertEquals(listOf(1), store.history(app.id))
            store.readableDatabase.rawQuery("SELECT COUNT(*) FROM record_rows WHERE text_2 IS NULL AND key_2 IS NULL AND fold_2 IS NULL",
                null).use { assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0)) }
        }
    }

    @Test fun differentTypesAreInitializedOnlyOnceAndNewEntriesRequireTheField() {
        AppStore(context, null).use { store ->
            val app = store.create(parseForm("Notes|log|title:text,body:text|count()|unique(title)"))
            val note = mapOf("title" to "First", "body" to "Example")
            var current = store.act(AppCall(app.id, 1, "insert", note))
            for (text in listOf("Add a decimal field fee with default 2.15",
                "Add a date field due_date with default 2024-02-29", "Add a text field note with default O'Brien")) {
                val edit = requireNotNull(proposeEvolution(text, current.definition))
                current = store.evolve(current, edit)
            }
            val expected = note + mapOf("fee" to "2.15", "due_date" to "2024-02-29", "note" to "O'Brien")
            assertEquals(expected, current.data.records.single())
            assertThrows(IllegalArgumentException::class.java) { store.act(AppCall(app.id, 4, "insert", note)) }
            val second = expected + mapOf("title" to "Second", "fee" to "4.00", "note" to "New")
            val result = store.act(AppCall(app.id, 4, "insert", second))
            assertEquals(listOf(expected, second), result.data.records)
            assertEquals(ActionResult.Sum("fee", "6.15"), store.invoke(AppCall(app.id, 4, "total", mapOf("field" to "fee"))))
        }
    }

    @Test fun homeSelectsOneOfTwoDesignsAndRoutesTheEditLocally() {
        AppStore(context, null).use { store ->
            val first = store.create(billing)
            val second = store.create(billing)
            val saved = store.act(AppCall(first.id, 1, "insert", line))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context) { _, _ -> error("No model") }
                settled()
                work.phone = PhoneModel.QWEN3
                assertTrue(work.submitCommand(request))
                val choice = work.question as Prompt.Edit
                assertEquals(2, choice.options.size)
                assertNull(work.current)
                assertTrue(work.submitCommand("cancel"))
                assertEquals(saved, store.get(first.id))
                assertTrue(work.submitCommand(request))
                assertTrue(work.submitCommand(first.design().label()))
                settled()
                assertEquals(change, work.evolution)
                assertEquals(Page.Preview, work.page)
                assertEquals(line + ("payment_status" to "Unknown"), change.preview(saved.data).records.single())
                assertEquals(saved, store.get(first.id))
                work.confirm()
                settled()
                assertEquals(2, store.get(first.id).revision)
                assertEquals(second, store.get(second.id))
                assertNull(work.evolution)
            }
        }
    }
}
