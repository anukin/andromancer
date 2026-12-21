package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedSaleStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stock = parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
    private val sale = "Invoice Reed for 3 Prints at 12.50 on 2026-02-14 and deduct from Stock"
    private val item = mapOf("item" to "Prints", "units" to "10.00", "price" to "9.00")

    private fun AppStore.prepare(text: String = sale) =
        reviewEntry(requireNotNull(parseEntryOrder(text)).plans(designs()).single())

    @Test fun theSecondWriteFailingRollsBackInvoiceAndBothRecordVersions() {
        AppStore(context, null).use { store ->
            val invoices = store.create(parseForm(DATED_INVOICE))
            val app = store.create(stock)
            val old = store.act(AppCall(app.id, 1, "insert", item))
            val review = store.prepare()
            store.writableDatabase.execSQL("""CREATE TRIGGER block_stock BEFORE UPDATE ON record_rows
                WHEN old.app_id = ${app.id} BEGIN SELECT RAISE(ABORT, 'stock unavailable'); END""")
            assertThrows(IllegalStateException::class.java) { store.confirmEntry(review) }
            assertEquals(invoices, store.get(invoices.id))
            assertEquals(old, store.get(app.id))
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(review) }
        }
    }

    @Test fun changedStockShortagesMissingProductsAndEditedAppsCannotLeaveAnInvoiceBehind() {
        AppStore(context, null).use { store ->
            val invoices = store.create(parseForm(PAYMENT_INVOICE))
            val app = store.create(stock)
            store.act(AppCall(app.id, 1, "insert", item))
            for (text in listOf(sale.replace("3 Prints", "11 Prints"), sale.replace("Prints", "Posters"))) {
                assertThrows(IllegalArgumentException::class.java) { store.prepare(text) }
            }
            val preview = store.prepare()
            store.runCommand(store.registry().single { it.id == app.id },
                requireNotNull(parseCommand("Sell 1 of Prints from Stock")))
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(preview) }
            val stale = store.prepare()
            val changed = store.edit(app.id, 1, stock.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(stale) }
            assertEquals(changed, store.get(app.id))
            assertEquals(invoices, store.get(invoices.id))
        }
    }

    @Test fun oneAtomicSaleWorksAcrossTwoPagedAppsAndKeepsTheOriginalStockPrice() {
        AppStore(context, null).use { store ->
            val invoices = store.create(parseForm(PAYMENT_INVOICE))
            val app = store.create(stock)
            store.act(AppCall(app.id, 1, "insert", item))
            repeat(60) { i ->
                store.invoke(AppCall(app.id, 1, "insert", item + ("item" to "Poster $i")))
                store.invoke(AppCall(invoices.id, 1, "insert", mapOf("customer" to "Other", "job" to "Poster $i",
                    "quantity" to "1", "price" to "1", "date" to "2026-02-20", "payment_status" to "paid")))
            }
            val draft = store.prepare()
            assertEquals("sell", draft.changes.last().call().action)
            store.confirmEntry(draft)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(draft) }
            val stockRows = store.get(app.id)
            assertEquals(item + ("units" to "7.00"), store.recordPage(stockRows, search = "prints").rows.single().value)
            val result = store.get(invoices.id)
            assertEquals(61, result.entryCount)
            assertEquals("97.50", result.overview!!.metrics.values.single())
            assertEquals("12.50", store.recordPage(result, search = "Reed").rows.single().value["price"])
        }
    }
}
