package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedRequestTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun aLinkedSaleNeedsOneReviewThatShowsBothAppsAndOneExplicitSave() {
        AppStore(context, null).use { store ->
            val bill = store.create(parseForm(PAYMENT_INVOICE))
            val stock = store.create(parseForm("Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)"))
            val item = mapOf("item" to "Prints", "units" to "10.00", "price" to "12.50")
            val before = store.act(AppCall(stock.id, 1, "insert", item))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                settled()
                val request = "Invoice Reed for 3 Prints at 12.50 on 2026-02-14 in Invoice status and deduct from Stock"
                assertTrue(work.submitCommand(request))
                settled()
                assertTrue("Expected a linked review, got " + work.error, work.entryStep is EntryStep.Choose)
                val choice = (work.entryStep as EntryStep.Choose).options.single()
                assertEquals(stock.id, choice.stock?.id)
                assertEquals(bill.id, choice.source.id)
                work.reviewEntry(choice)
                settled()
                val draft = (work.entryStep as EntryStep.Review).draft
                assertEquals(listOf(bill.id, stock.id), draft.changes.map { it.source.id })
                assertEquals(item + ("units" to "7.00"), draft.changes.last().after)
                assertEquals(before, store.get(stock.id))
                assertEquals(bill, store.get(bill.id))
                work.saveEntry(draft)
                settled()
                assertNull(work.error)
                assertEquals(1, store.get(bill.id).entryCount)
                assertEquals("7.00", store.get(stock.id).data.records.single()["units"])
                assertEquals("Unknown", store.get(bill.id).data.records.single()["payment_status"])
            }
        }
    }
}
