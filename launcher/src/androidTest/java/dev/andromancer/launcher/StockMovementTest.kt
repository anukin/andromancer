package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class StockMovementTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stock = parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
    private val item = mapOf("item" to "Prints", "units" to "10.00", "price" to "9.00")
    private val sale = "Invoice Reed for 3 Prints at 12.50 on 2026-02-14 and deduct from Stock"

    private fun AppStore.item(app: SavedApp, name: String = "Prints") =
        stockItems(app, search = name).items.single { it.name == name }

    private fun AppStore.command(app: SavedApp, text: String) =
        runCommand(registry().single { it.id == app.id }, requireNotNull(parseCommand(text)))

    private fun AppStore.update(app: SavedApp, changes: Map<String, String>): SavedApp {
        val row = recordPage(app, search = "Prints").rows.single()
        return act(AppCall(app.id, 1, "update", row.arguments() + row.value + changes), row.id, app.recordVersion)
    }

    @Test fun ordinaryWritesProduceOnlyRealMovementsAndRejectedWritesLeaveHistoryAlone() {
        AppStore(context, null).use { db ->
            var app = db.create(stock)
            app = db.act(AppCall(app.id, 1, "insert", item))
            var product = db.item(app)
            assertEquals(listOf(StockKind.OPENING), db.stockHistory(app, product).movements.map { it.kind })
            assertEquals(10L, db.stockHistory(app, product).movements.single().balance)
            db.command(app, "Receive 4 of Prints into Stock")
            app = db.get(app.id)
            db.command(app, "Sell 3 of Prints from Stock")
            app = db.get(app.id)
            product = db.item(app)
            val before = db.stockHistory(app, product)
            assertEquals(listOf(StockKind.SOLD, StockKind.RECEIVED, StockKind.OPENING), before.movements.map { it.kind })
            assertEquals(listOf(-3L, 4L, 10L), before.movements.map { it.delta })
            assertEquals(listOf(11L, 14L, 10L), before.movements.map { it.balance })
            app = db.update(app, mapOf("price" to "12.00"))
            app = db.update(app, mapOf("units" to "11.00"))
            assertEquals(before.movements, db.stockHistory(app, db.item(app)).movements)
            app = db.update(app, mapOf("units" to "6.00"))
            val adjusted = db.stockHistory(app, db.item(app))
            assertEquals(StockKind.COUNT, adjusted.movements.first().kind)
            assertEquals(-5L, adjusted.movements.first().delta)
            assertEquals(6L, adjusted.movements.first().balance)
            assertThrows(IllegalArgumentException::class.java) {
                db.act(AppCall(app.id, 1, "insert", item))
            }
            assertEquals(adjusted.movements, db.stockHistory(db.get(app.id), db.item(db.get(app.id))).movements)
        }
    }

    @Test fun invoiceDeductionAndFailureShareTheStockTransaction() {
        AppStore(context, null).use { db ->
            val invoice = db.create(parseForm(DATED_INVOICE))
            var app = db.create(stock)
            app = db.act(AppCall(app.id, 1, "insert", item))
            fun review() = db.reviewEntry(requireNotNull(parseEntryOrder(sale)).plans(db.designs()).single())
            val failed = review()
            db.writableDatabase.execSQL("""CREATE TRIGGER block_stock BEFORE UPDATE ON record_rows
                WHEN old.app_id = ${app.id} BEGIN SELECT RAISE(ABORT, 'stock unavailable'); END""")
            assertThrows(IllegalStateException::class.java) { db.confirmEntry(failed) }
            assertEquals(invoice, db.get(invoice.id))
            assertEquals(listOf(StockKind.OPENING), db.stockHistory(app, db.item(app)).movements.map { it.kind })
            db.writableDatabase.execSQL("DROP TRIGGER block_stock")
            db.confirmEntry(review())
            app = db.get(app.id)
            val history = db.stockHistory(app, db.item(app))
            assertEquals(listOf(StockKind.SOLD, StockKind.OPENING), history.movements.map { it.kind })
            assertEquals(-3L, history.movements.first().delta)
            assertEquals(7L, history.movements.first().balance)
            assertEquals(LocalDate.parse("2026-02-14"), history.movements.first().day)
            assertEquals(1, db.get(invoice.id).entryCount)
        }
    }

    @Test fun lowListFiltersBeforePagingAndThresholdsAreScopedToLiveRows() {
        AppStore(context, null).use { db ->
            var app = db.create(stock)
            val other = db.create(stock)
            repeat(30) { i -> db.act(AppCall(app.id, 1, "insert", item + ("item" to "Box ${i.toString().padStart(2, '0')}"))) }
            db.act(AppCall(other.id, 1, "insert", item + ("item" to "Box 00")))
            app = db.get(app.id)
            repeat(30) { i ->
                val target = db.item(app, "Box ${i.toString().padStart(2, '0')}")
                app = db.setReorder(app, target, 10)
            }
            val first = db.stockItems(app, lowOnly = true)
            val second = db.stockItems(app, lowOnly = true, offset = 25)
            assertEquals(30, first.total)
            assertEquals(30, first.low)
            assertEquals(25, first.items.size)
            assertEquals(5, second.items.size)
            assertTrue(first.items.all { it.low })
            assertTrue(first.items.map { it.id }.intersect(second.items.map { it.id }.toSet()).isEmpty())
            assertEquals(1, db.stockItems(app, lowOnly = true, search = "Box 00").total)
            assertEquals(0, db.stockItems(db.get(other.id), lowOnly = true).total)
            val old = app
            val target = db.item(app, "Box 00")
            app = db.setReorder(app, target, 0)
            assertThrows(IllegalArgumentException::class.java) { db.stockItems(old) }
            assertFalse(db.item(app, "Box 00").low)
            app = db.setReorder(app, db.item(app, "Box 00"), null)
            assertNull(db.item(app, "Box 00").reorder)
            val row = db.recordPage(app, search = "Box 00").rows.single()
            app = db.act(AppCall(app.id, 1, "delete", row.arguments()), row.id, app.recordVersion)
            app = db.act(AppCall(app.id, 1, "insert", item + ("item" to "Box 00")))
            assertNull(db.item(app, "Box 00").reorder)
            assertEquals(listOf(StockKind.OPENING), db.stockHistory(app, db.item(app, "Box 00")).movements.map { it.kind })
        }
    }

    @Test fun historyPagesIncludeEveryMovementInNewestFirstOrder() {
        AppStore(context, null).use { db ->
            var app = db.create(stock)
            app = db.act(AppCall(app.id, 1, "insert", item))
            repeat(27) {
                db.command(app, "Receive 1 of Prints into Stock")
                app = db.get(app.id)
            }
            val product = db.item(app)
            val first = db.stockHistory(app, product)
            val second = db.stockHistory(app, product, 25)
            assertEquals(28, first.total)
            assertEquals(25, first.movements.size)
            assertEquals(3, second.movements.size)
            assertEquals((37L downTo 10L).toList(), (first.movements + second.movements).map { it.balance })
            assertEquals(StockKind.OPENING, second.movements.last().kind)
        }
    }
}
