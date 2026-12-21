package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlin.time.TimeSource
import org.junit.Assert.*
import org.junit.Test

class StockConversationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stock = parseForm("Paper Stock|log|note:text,sku:text,price:decimal,qty:whole|product(qty,price)|adjust(qty) unique(sku)")
    private val item = mapOf("sku" to "Prints", "note" to "Private supplier", "price" to "9.00", "qty" to "10.00")
    private val request = "Reed wants 3 prints. Do we have enough stock in Paper Stock?"

    private fun permit(app: SavedApp, text: String = request) =
        StockPermit(requireNotNull(parseStockQuestion(text)).queries(listOf(app.design())).single())

    private fun AppStore.plan(result: StockAnswer): EntryPlan {
        val order = requireNotNull(StockOrder.fromAnswer(result, TimeSource.Monotonic.markNow()))
        val invoice = requireNotNull(parseStockInvoice("Bill them twelve dollars and fifty cents each and deduct stock",
            order, LocalDate.of(2026, 2, 15)))
        return stockPlans(order, invoice, null).single()
    }

    @Test fun oneApprovalReadsOnlyOneExactItemAndTheReviewedSaleKeepsThatStockIdentity() {
        AppStore(context, null).use { store ->
            val invoices = store.create(parseForm(DATED_INVOICE))
            val other = store.create(stock)
            val app = store.create(stock)
            val untouched = store.act(AppCall(other.id, 1, "insert", item + ("qty" to "123")))
            store.act(AppCall(app.id, 1, "insert", item))
            repeat(30) { i ->
                store.invoke(AppCall(app.id, 1, "insert", item + ("sku" to "Prints $i")))
            }
            val original = store.get(app.id)
            val approval = permit(app)
            val result = store.checkStock(approval)
            assertThrows(IllegalArgumentException::class.java) { store.checkStock(approval) }
            assertEquals("Prints", result.product)
            assertEquals(10, result.available)
            assertTrue(result.message.contains("10") && result.message.contains("7"))
            assertFalse(result.message.contains("Private supplier") || result.message.contains("9.00"))
            val review = store.reviewEntry(store.plan(result))
            assertEquals(original, store.get(app.id))
            assertEquals(invoices, store.get(invoices.id))
            store.confirmEntry(review)
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(review) }
            val saved = store.recordPage(store.get(invoices.id)).rows.single().value
            assertEquals("Reed", saved["customer"])
            assertEquals("Prints", saved["job"])
            assertEquals("12.50", saved["price"])
            assertEquals(7, store.checkStock(permit(app)).available)
            assertEquals(untouched, store.get(other.id))
        }
    }

    @Test fun failedLookupsSpendApprovalAndNeverSubstituteAnotherProductOrRevision() {
        AppStore(context, null).use { store ->
            val app = store.create(stock)
            store.act(AppCall(app.id, 1, "insert", item + ("sku" to "Prints 2")))
            val missing = permit(app)
            assertThrows(IllegalArgumentException::class.java) { store.checkStock(missing) }
            store.act(AppCall(app.id, 1, "insert", item))
            assertThrows(IllegalArgumentException::class.java) { store.checkStock(missing) }
            val shortage = store.checkStock(permit(app, request.replace("3 prints", "13 prints")))
            assertFalse(shortage.canInvoice)
            assertTrue(shortage.message.contains("Short by 3"))
            val stale = permit(app)
            val edited = store.edit(app.id, 1, stock.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { store.checkStock(stale) }
            assertEquals(10, store.checkStock(permit(edited)).available)
            // Simulate duplicate data in a legacy store, bypassing the normal unique constraint.
            store.writableDatabase.insertRecord(app.id, RecordColumns(stock.fields), item + ("sku" to "PRINTS"))
            assertThrows(IllegalArgumentException::class.java) { store.checkStock(permit(edited)) }
        }
    }

    @Test fun evenRestoringTheOriginalQuantityInvalidatesTheAnswerBeforeReview() {
        AppStore(context, null).use { store ->
            val invoices = store.create(parseForm(DATED_INVOICE))
            val app = store.create(stock)
            store.act(AppCall(app.id, 1, "insert", item))
            val answer = store.checkStock(permit(app))
            val plan = store.plan(answer)
            for (command in listOf("Sell 1 of Prints from Paper Stock", "Receive 1 of Prints into Paper Stock")) {
                store.runCommand(store.registry().single { it.id == app.id }, requireNotNull(parseCommand(command)))
            }
            assertThrows(IllegalArgumentException::class.java) { store.reviewEntry(plan) }
            assertThrows(IllegalArgumentException::class.java) { store.plan(answer) }
            val fresh = store.checkStock(permit(app))
            assertEquals(answer.available, fresh.available)
            assertNotEquals(answer.version, fresh.version)
            val review = store.reviewEntry(store.plan(fresh))
            store.act(AppCall(app.id, 1, "insert", item + ("sku" to "Other")))
            assertThrows(IllegalArgumentException::class.java) { store.confirmEntry(review) }
            assertEquals(invoices, store.get(invoices.id))
        }
    }
}
