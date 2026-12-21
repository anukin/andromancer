package dev.andromancer.launcher

import java.time.LocalDate
import java.time.DayOfWeek
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StockConversationTest {
    private val stock = SavedDesign(1, 2,
        parseForm("Paper Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)"))
    private val invoice = SavedDesign(2, 1, parseForm(DATED_INVOICE))
    private val other = SavedDesign(3, 2, invoice.definition.copy(title = "Studio Orders"))
    private val today = LocalDate.of(2026, 2, 15)
    private val answer = StockAnswer(StockQuery(stock, StockQuestion("prints", 3, "Reed")), "Prints", 10, 17)
    private val order = requireNotNull(StockOrder.fromAnswer(answer, TimeSource.Monotonic.markNow()))
    private val bill = "Invoice Reed at 12.50 each and deduct from stock"

    private fun question(text: String) = requireNotNull(parseStockQuestion(text))
    private fun follow(text: String, context: StockAnswer = answer) =
        requireNotNull(parseStockInvoice(text, StockOrder.fromAnswer(context, TimeSource.Monotonic.markNow()), today))

    @Test fun questionsKeepTheExactProductQuantityAndOptionalName() {
        assertEquals(StockQuestion("Prints", 3, target = "Paper Stock"),
            question("Do we have enough stock for 3 Prints in Paper Stock?"))
        assertEquals(StockQuestion("Prints", 3, "Reed"),
            question("Reed wants 3 Prints. Do we have enough stock?"))
        assertEquals(StockQuestion("business cards", 50),
            question("A customer wants fifty business cards. Do we have enough stock?"))
        assertEquals(StockQuestion("A4 Prints", 23, "Reed Lane", "Stock"),
            question("Reed Lane needs twenty-three A4 Prints do we have enough stock in Stock"))
        assertEquals(StockQuestion("Prints", 3, target = "Stock"),
            question("Do we have 3 Prints in stock in Stock?"))
        assertEquals(StockQuestion("Print", 1), question("Is there enough inventory for one Print?"))
        assertEquals(StockQuestion("Prints", null), question("How many Prints do we have in stock?"))
        assertEquals(StockQuestion("A5 cards", null, target = "Stock"),
            question("How many A5 cards are on hand in Stock?"))
        assertEquals(125, question("Do I have enough stock for one hundred and twenty five cards?").quantity)
        assertNull(parseStockQuestion("Sell 3 of Prints from Paper Stock"))
        assertNull(parseStockQuestion("How many invoices do I have?"))
    }

    @Test fun stockQuestionsCannotSmuggleOtherActionsOrGuessNumbers() {
        for (items in listOf("zero Prints", "1.5 Prints", "two point five Prints", "three four Prints",
            "two dozen Prints", "3 Prints and 2 Pens", "3 Prints or 4 Cards", "three Prints then sell them",
            "three Prints in Stock and email Reed", "1000000000 Prints", "3 Prints; send a message")) {
            assertThrows(items, IllegalArgumentException::class.java) {
                question("Do we have enough stock for $items?")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            question("Add milk to my list and Reed wants three Prints. Do we have enough stock?")
        }
    }

    @Test fun choicesUseOnlyCompatibleDesignsAndKeepDuplicateTitlesDistinct() {
        val duplicate = stock.copy(id = 4)
        val third = stock.copy(id = 5, definition = stock.definition.copy(title = "Warehouse"))
        val supplier = SavedDesign(6, 1,
            parseForm("Paper Stock|log|supplier:text,units:whole|sum(units)|adjust(units) unique(supplier)"))
        val apps = listOf(stock, duplicate, invoice, supplier, third)
        val named = question("Do we have enough stock for three Prints in paper stock?")
        assertEquals(listOf(stock, duplicate), named.queries(apps).map { it.source })
        assertEquals(listOf(stock, duplicate, third), named.copy(target = null).queries(apps).map { it.source })
        assertThrows(IllegalArgumentException::class.java) { named.queries(listOf(supplier, third)) }
        val revoked = StockPermit(named.queries(apps).first())
        revoked.revoke()
        assertThrows(IllegalArgumentException::class.java) { revoked.consume() }
    }

    @Test fun followUpUsesSavedProductSpellingAndExplicitUnitPrice() {
        val expected = EntryRequest.Invoice("Reed", "Prints", "3", "12.50", "2026-02-15", null)
        assertEquals(expected, follow(bill))
        for (price in listOf("$12.50", "12.5 dollars", "twelve dollars and fifty cents",
            "twelve point fifty", "twelve point five zero")) {
            assertEquals(expected, follow("Bill them $price each and deduct the stock."))
        }
        assertEquals("15.00", follow("Bill them fifteen dollars each and deduct from stock").price)
        assertEquals("0.15", follow("Bill them fifteen cents per unit and deduct from stock").price)
        assertEquals("12.05", follow("Bill them twelve point oh five per item and deduct from stock").price)
        val unnamed = answer.copy(query = StockQuery(stock, StockQuestion("Prints", 3)))
        assertEquals(expected.copy(customer = "Lane Reed", price = "15.00", date = "2026-02-14", target = "Studio Orders"),
            follow("Invoice Lane Reed for 15 dollars each on 2026-02-14 in Studio Orders and deduct from stock", unnamed))
        for (missing in listOf("them 15", "twelve fifty", "the customer 15", "Reed 20 at 15", "someone at 15")) {
            assertThrows(IllegalArgumentException::class.java) { follow("Bill $missing each and deduct the stock", unnamed) }
        }
        assertNull(parseStockInvoice("How many invoices?", order, today))
    }

    @Test fun noInvoiceFromShortagesOrCountsOrAmbiguousFollowUps() {
        assertTrue(answer.copy(available = 3).canInvoice)
        for (invalid in listOf(answer.copy(available = 2), answer.copy(query = StockQuery(stock, StockQuestion("Prints", null))))) {
            assertFalse(invalid.canInvoice)
            assertThrows(IllegalArgumentException::class.java) { follow(bill, invalid) }
        }
        for (bad in listOf("Bill them at 45 total and deduct stock", "Invoice Reed at 12.50 each",
            "Bill them and deduct the stock", "Bill them 15 or 17 each and deduct stock",
            "Bill them twelve fifty each and deduct stock", "Bill them 0 each and deduct stock",
            "Bill them 1.234 each and deduct stock", "Invoice Reed at 15 and deduct stock",
            "Invoice Reed and Lane at 15 each and deduct stock", bill.replace("Reed", "Lane"),
            bill.replace("each", "each on 2026-02-30"), "$bill and send it", "$bill in Another Store")) {
            assertThrows(bad, IllegalArgumentException::class.java) { follow(bad) }
        }
    }

    @Test fun preferenceAndExplicitInvoiceChoicesNeverRebindTheCheckedStock() {
        val duplicate = stock.copy(id = 4)
        val apps = listOf(invoice, other, stock, duplicate)
        val request = follow(bill)
        val options = order.plans(request, apps)
        assertEquals(listOf(invoice, other), options.map { it.source })
        assertTrue(options.all { it.stock == stock && it.order?.version == 17L })
        val preferred = InvoiceTarget(invoice)
        assertEquals(invoice, order.plans(request, apps, preferred).single().source)
        assertEquals(other, order.plans(request.copy(target = "Studio Orders"), apps, preferred).single().source)
        assertThrows(IllegalArgumentException::class.java) { order.plans(request, apps, preferred.copy(revision = 2)) }
        assertThrows(IllegalArgumentException::class.java) { order.plans(request, apps - stock) }
        assertThrows(IllegalArgumentException::class.java) { order.plans(request.copy(job = "Poster"), apps) }
        assertThrows(IllegalArgumentException::class.java) { order.plans(request.copy(quantity = "4"), apps) }
    }

    @Test fun cancellingAStockReadRevokesTheUnspentPermitAndDiscardsTheLateResult() = runBlocking {
        val started = CompletableDeferred<StockPermit>()
        val resume = CountDownLatch(1)
        var exported: QuestionContext? = null
        val q = RecordQuestions(this, { listOf(stock) }, { DayOfWeek.MONDAY },
            { error("Unexpected aggregate") }, { _, _ -> error("Unexpected inference") }, readStock = { permit ->
                started.complete(permit)
                check(resume.await(5, TimeUnit.SECONDS))
                answer
            }, onFollowUp = { exported = it })
        q.start("Reed wants three prints. Do we have enough stock?", PhoneModel.QWEN3)
        coroutineContext.job.children.toList().joinAll()
        val review = q.step as QuestionStep.StockReview
        q.allowOnce(review)
        val permit = withTimeout(5_000) { started.await() }
        try {
            q.cancel()
            assertThrows(IllegalArgumentException::class.java) { permit.consume() }
        } finally {
            resume.countDown()
        }
        coroutineContext.job.children.toList().joinAll()
        q.allowOnce(review)
        assertNull(q.step)
        assertNull(exported)
    }

    @Test fun stockAndCalendarFollowUpsCannotBorrowAnUnrelatedContext() = runBlocking {
        val q = RecordQuestions(this, { listOf(stock) }, { DayOfWeek.MONDAY },
            { error("Unexpected read") }, { _, _ -> error("Unexpected inference") })
        q.start("What about last month?", PhoneModel.QWEN3, order)
        coroutineContext.job.children.toList().joinAll()
        assertNull(q.previous)
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)
        q.edit(bill)
        q.propose()
        assertEquals(CHECK_AGAIN, q.issue)
        assertNull(q.previous)
    }
}
