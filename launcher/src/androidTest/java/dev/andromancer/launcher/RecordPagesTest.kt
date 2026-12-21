package dev.andromancer.launcher

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordPagesTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val invoice = parseForm(DATED_INVOICE)
    private fun invoiceLine(i: Int) = mapOf(
        "customer" to if (i == 1) "Café %_'一" else "Company " + i % 53,
        "job" to "Line $i", "date" to "2026-03-" + (1 + i % 27).toString().padStart(2, '0'),
        "quantity" to "3.00", "price" to "1.50",
    )

    private fun AppStore.seed(app: SavedApp, n: Int, make: (Int) -> Record) {
        val db = writableDatabase
        val columns = RecordColumns(app.definition.fields)
        db.beginTransaction()
        try {
            for (i in 1..n) db.insertRecord(app.id, columns, make(i))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Test fun tenThousandInvoicesPageOnceInDateOrderAndAllContributeToApprovedReports() {
        val dbName = "paged-" + System.nanoTime() + ".db"
        val id = AppStore(context, dbName).use { store ->
            val app = store.create(invoice)
            val other = store.create(invoice)
            store.seed(app, 9999, ::invoiceLine)
            store.invoke(AppCall(other.id, 1, "insert", invoiceLine(1)))
            val saved = store.act(AppCall(app.id, 1, "insert", invoiceLine(10000)))
            assertEquals(10000, saved.entryCount)
            assertThrows(IllegalArgumentException::class.java) {
                store.invoke(AppCall(app.id, 1, "insert", invoiceLine(10001)))
            }
            app.id
        }
        AppStore(context, dbName).use { store ->
            val start = SystemClock.elapsedRealtimeNanos()
            val app = store.get(id)
            val overview = requireNotNull(app.overview)
            assertTrue(app.data.records.isEmpty())
            assertEquals(10000, overview.count)
            assertEquals("45000.00", overview.metrics.values.single())
            val first = SystemClock.elapsedRealtimeNanos()
            val seen = mutableSetOf<Long>()
            var page = overview.first
            var pages = 0
            var lastDate = ""
            var lastIndex = -1
            while (true) {
                assertEquals(25, page.rows.size)
                assertEquals(10000, page.total)
                pages++
                for (row in page.rows) {
                    assertTrue(seen.add(row.id))
                    val day = row.value.getValue("date")
                    assertTrue(lastDate.isEmpty() || day < lastDate || day == lastDate && row.index > lastIndex)
                    assertEquals("Line " + (row.index + 1), row.value["job"])
                    lastIndex = row.index
                    lastDate = day
                }
                page = store.recordPage(app, page.next ?: break)
            }
            val end = SystemClock.elapsedRealtimeNanos()
            assertEquals(400, pages)
            assertEquals(10000, seen.size)
            assertEquals(0, store.recordPage(app, search = "CAFÉ %_'一").rows.single().index)
            assertEquals(10000, store.recordPage(app, search = "1.50").total)
            assertEquals(0, store.recordPage(app, search = "x' OR 1=1 --").total)
            val issued = LocalDate.parse("2026-03-02")
            val day = store.recordPage(app, day = issued)
            assertEquals(371, day.total)
            assertEquals(27, day.marked.size)
            assertEquals(0, day.rows.first().index)
            val summary = store.invoke(AppCall(app.id, 1, "summary")) as ActionResult.Items
            assertTrue(summary.values.first() == "Entries · 10000" && summary.values.last().endsWith("45000.00"))
            for (measure in listOf(QuestionMeasure.INVOICE, QuestionMeasure.MONTHLY_BILLING)) {
                val intent = RecordIntent(measure, if (measure == QuestionMeasure.INVOICE)
                    QuestionPeriod.LAST_MONTH else QuestionPeriod.ALL)
                val query = recordQueries(listOf(app.design()), intent, LocalDate.parse("2026-04-01"),
                    DayOfWeek.MONDAY).choices.single()
                val result = store.answer(RecordPermit(query))
                assertEquals(10000, result.entries)
                assertEquals("45000.00", result.value)
            }
            runner.sendStatus(0, Bundle().apply {
                putString("stream", "\nPAGING rows=10000 pages=$pages first_us=" + (first - start) / 1000 +
                    " walk_ms=" + (end - first) / 1000000 + " total=45000.00\n")
            })
        }
    }

    @Test fun cursorsAndWritesAreBoundToTheAppVersionSelectionAndStableIdentity() {
        AppStore(context, null).use { store ->
            val saved = store.create(invoice)
            val other = store.create(invoice)
            store.seed(saved, 57, ::invoiceLine)
            store.seed(other, 57, ::invoiceLine)
            val app = store.get(saved.id)
            val cursor = requireNotNull(app.overview!!.first.next)
            val second = store.recordPage(app, cursor)
            val third = store.recordPage(app, second.next)
            assertEquals(7, third.rows.size)
            assertNull(third.next)
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(app, cursor, "Line") }
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(store.get(other.id), cursor) }
            val old = third.rows.last()
            val edit = AppCall(app.id, 1, "update", old.arguments() + old.value + ("job" to "Corrected"))
            assertThrows(IllegalArgumentException::class.java) { store.act(edit, old.id + 1, app.recordVersion) }
            val changed = store.act(edit, old.id, app.recordVersion)
            assertEquals(old.id, store.recordPage(changed, search = "Corrected").rows.single().id)
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(changed, cursor) }
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(app) }
            assertThrows(IllegalArgumentException::class.java) { store.act(edit, old.id, app.recordVersion) }
            val current = store.recordPage(changed, search = "Corrected").rows.single()
            val result = store.act(AppCall(app.id, 1, "delete", current.arguments()), current.id, changed.recordVersion)
            assertEquals(56, result.entryCount)
            assertEquals(0, store.recordPage(result, search = "Corrected").total)
            assertEquals(57, store.get(other.id).entryCount)
            assertEquals(57, store.recordPage(store.get(other.id)).total)
            val compact = store.edit(app.id, 1, invoice.copy(layout = "compact"))
            assertEquals(56, compact.entryCount)
            assertThrows(IllegalArgumentException::class.java) { store.recordPage(result) }
            assertEquals(56, store.restore(app.id, 2, 1).entryCount)
        }
    }

    @Test fun trackersFilterBeforePagingAndKeepLegacyUnpagedQueriesBounded() {
        AppStore(context, null).use { store ->
            val saved = store.create(expenseTracker())
            store.seed(saved, 127) { i ->
                mapOf("category" to if (i % 2 == 1) "Café" else "Food", "date" to "2026-01-01",
                    "amount" to if (i % 2 == 1) "0.01" else "100.00")
            }
            val app = store.get(saved.id)
            val filters = mapOf("eq.category" to "CAFÉ", "from.date" to "2026-01-01")
            val page = store.recordPage(app, filters = filters)
            assertEquals(64, page.total)
            assertEquals(126, page.rows.first().index)
            assertEquals("0.64", page.sums["amount"])
            val next = store.recordPage(app, page.next, filters = filters)
            assertEquals(76, next.rows.first().index)
            assertEquals("0.64", next.sums["amount"])
            assertEquals("6300.64", app.overview!!.first.sums["amount"])
            assertEquals(64, (store.invoke(AppCall(app.id, 1, "query", filters)) as ActionResult.Rows).values.size)
            assertThrows(IllegalArgumentException::class.java) { store.invoke(AppCall(app.id, 1, "query")) }
            val parsed = requireNotNull(parseCommand("I spent 0.36 on Café"))
            assertTrue(store.runCommand(store.registry().single(), parsed).message.contains("Café"))
            assertEquals("6301.00", store.get(app.id).overview!!.first.sums["amount"])
        }
    }

    @Test fun stockAndCycleChangesCheckUnseenRowsAndCanCrossTheBoundaryInEitherDirection() {
        AppStore(context, null).use { store ->
            val stock = store.create(parseForm("Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)"))
            fun unit(i: Int) = mapOf("item" to "Box $i", "units" to "3.00")
            store.seed(stock, 30, ::unit)
            val target = store.registry().single()
            val reply = store.runCommand(target, requireNotNull(parseCommand("Sell 2 of Box 1 from Stock")))
            assertTrue(reply.message.contains("1.00 in stock"))
            assertEquals("1.00", store.recordPage(store.get(stock.id), search = "Box 1").rows.last().value["units"])
            assertThrows(IllegalArgumentException::class.java) {
                store.invoke(AppCall(stock.id, 1, "insert", unit(1) + ("item" to "box 1")))
            }
            val old = store.recordPage(store.get(stock.id)).rows.first()
            assertThrows(IllegalArgumentException::class.java) {
                store.act(AppCall(stock.id, 1, "update", old.arguments() + unit(1)))
            }
            assertEquals(30, store.get(stock.id).entryCount)
            val cycle = store.create(periodTracker())
            fun date(i: Int) = mapOf(PERIOD_START to LocalDate.parse("2020-01-01").plusDays(28L * i).toString())
            store.seed(cycle, 25, ::date)
            assertNull(store.get(cycle.id).overview)
            val paged = store.act(AppCall(cycle.id, 1, "insert", date(26)))
            assertEquals(date(27).getValue(PERIOD_START), paged.overview!!.estimate.toString())
            assertThrows(IllegalArgumentException::class.java) { store.invoke(AppCall(cycle.id, 1, "insert", date(1))) }
            val small = store.act(AppCall(cycle.id, 1, "remove_start", date(1)))
            assertNull(small.overview)
            assertEquals((2..26).map(::date), small.data.records)
        }
    }
}
