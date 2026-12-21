package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StockQuestionFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("stock-question-" + System.nanoTime(), Context.MODE_PRIVATE)
    private val time = TestTimeSource()
    private val clock = Clock.fixed(Instant.parse("2026-02-15T17:00:00Z"), ZoneOffset.UTC)
    private val question = "Reed wants three Prints. Do we have enough stock in Paper Stock?"
    private val bill = "Bill them at 12.50 each and deduct from stock"
    private val line = mapOf("item" to "Prints", "price" to "9", "units" to "10")
    private val stock = parseForm("Paper Stock|log|item:text,units:whole,price:decimal|product(units,price)|adjust(units) unique(item)")
    private val orders = parseForm(PAYMENT_INVOICE).copy(title = "Studio Orders")

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private suspend fun CoroutineScope.workspace(store: AppStore): Workspace {
        val work = Workspace(store, this, PreferenceMemory(prefs), null, context, InvoiceReminders(prefs), clock, time) { _, _ ->
            throw AssertionError("Neither a stock request nor its follow-up belongs in a prompt")
        }
        work.phone = PhoneModel.QWEN3
        settled()
        return work
    }

    private suspend fun CoroutineScope.send(work: Workspace, input: String) {
        assertTrue(work.submitCommand(input))
        settled()
    }

    private suspend fun CoroutineScope.checked(work: Workspace, input: String = question): QuestionStep.StockResult {
        send(work, input)
        val q = work.questions
        val review = q.step as QuestionStep.StockReview
        assertNotNull(review.selected)
        assertNull(work.recentQuestion)
        q.allowOnce(review)
        settled()
        return q.step as QuestionStep.StockResult
    }

    @Test fun duplicateSourcesStaySeparateAndOnlyAnExplicitSaveChangesBothApps() {
        AppStore(context, null).use { store ->
            val invoices = store.create(orders)
            val another = store.create(orders.copy(title = "Other orders"))
            InvoiceReminders(prefs).remember(InvoiceTarget(invoices.design()))
            val inventory = store.create(stock)
            val other = store.create(stock)
            val untouched = store.act(AppCall(other.id, 1, "insert", line + ("units" to "77")))
            runBlocking {
                val work = workspace(store)
                send(work, "Ask my apps: $question")
                val q = work.questions
                val choice = q.step as QuestionStep.StockReview
                assertNull(choice.selected)
                assertEquals(setOf(inventory.id, other.id), choice.options.map { it.source.id }.toSet())
                q.allowOnce(choice)
                assertSame(choice, q.step)
                val requested = choice.options.single { it.source.id == inventory.id }
                q.select(choice, requested.copy())
                assertSame(choice, q.step)
                q.select(choice, requested)
                val stale = q.step as QuestionStep.StockReview
                q.select(stale, null)
                val again = q.step as QuestionStep.StockReview
                q.select(again, requested)
                q.allowOnce(stale)
                val review = q.step as QuestionStep.StockReview
                assertSame(requested, review.selected)
                // No row was available at planning or selection. Only the approved read can see it.
                val before = store.act(AppCall(inventory.id, 1, "insert", line))
                q.allowOnce(review)
                q.allowOnce(review)
                settled()
                val result = q.step as QuestionStep.StockResult
                assertEquals("Yes. Prints · 10 in stock. 7 would remain after 3.", result.answer.message)
                q.close()
                assertSame(result.followUp, work.recentQuestion)
                assertTrue(q.text.isEmpty())
                send(work, bill)
                assertNull(work.recentQuestion)
                assertNull(q.step)
                val plan = (work.entryStep as EntryStep.Choose).options.single()
                assertEquals(invoices.design(), plan.source)
                assertEquals(inventory.design(), plan.stock)
                assertEquals(EntryRequest.Invoice("Reed", "Prints", "3", "12.50", "2026-02-15", null), plan.request)
                work.reviewEntry(plan)
                settled()
                val draft = (work.entryStep as EntryStep.Review).draft
                assertEquals("7.00", draft.changes.last().after["units"])
                send(work, "yes")
                assertEquals(invoices, store.get(invoices.id))
                assertEquals(before, store.get(inventory.id))
                work.saveEntry(draft)
                settled()
                work.saveEntry(draft)
                settled()
                assertNull(work.error)
                val sale = store.get(invoices.id).data.records.single()
                assertEquals("Reed", sale["customer"])
                assertEquals("Unknown", sale["payment_status"])
                assertEquals("3.00", sale["quantity"])
                assertEquals("12.50", sale["price"])
                assertEquals("7.00", store.get(inventory.id).data.records.single()["units"])
                assertEquals(untouched, store.get(other.id))
                assertEquals(another, store.get(another.id))
                assertEquals(setOf("preferred"), prefs.all.keys)
                assertFalse(prefs.all.toString().contains("Reed"))
                assertFalse(prefs.all.toString().contains("Prints"))
                send(work, bill)
                assertNull(work.entryStep)
                assertEquals(CHECK_AGAIN, q.issue)
            }
        }
    }

    @Test fun askAgainCanCorrectAnAmbiguousPriceButCannotSwitchCustomerOrSaveAfterCancellation() {
        AppStore(context, null).use { store ->
            val invoices = store.create(orders)
            val first = store.create(stock)
            val before = store.act(AppCall(first.id, 1, "insert", line))
            runBlocking {
                val work = workspace(store)
                val q = work.questions
                work.ask()
                q.edit(question)
                q.propose()
                settled()
                q.allowOnce(q.step as QuestionStep.StockReview)
                settled()
                val answer = q.step as QuestionStep.StockResult
                q.askAnother(answer)
                for (bad in listOf("Bill them at 37.50 total and deduct from stock",
                    "Invoice Lane at 12.50 each and deduct from stock", "$bill and send the invoice")) {
                    q.edit(bad)
                    q.propose()
                    settled()
                    assertSame(QuestionStep.Entry, q.step)
                    assertNotNull(q.issue)
                    assertNull(work.entryStep)
                }
                q.edit("Invoice Reed for 12.50 each on 2026-02-14 in Studio Orders and deduct from stock")
                q.propose()
                settled()
                val choice = (work.entryStep as EntryStep.Choose).options.single()
                assertEquals("2026-02-14", (choice.request as EntryRequest.Invoice).date)
                work.reviewEntry(choice)
                settled()
                val draft = (work.entryStep as EntryStep.Review).draft
                work.endConversation()
                q.askAnother(answer)
                work.saveEntry(draft)
                settled()
                assertNull(work.entryStep)
                assertNull(q.step)
                assertEquals(invoices, store.get(invoices.id))
                assertEquals(before, store.get(first.id))
                assertTrue(prefs.all.isEmpty())
            }
        }
    }

    @Test fun aCountShortageCancelPauseOrOtherCommandNeverLendsAnOrderToTheNextRequest() {
        AppStore(context, null).use { store ->
            val invoices = store.create(orders)
            val first = store.create(stock)
            val before = store.act(AppCall(first.id, 1, "insert", line))
            runBlocking {
                val work = workspace(store)
                val q = work.questions
                suspend fun refused() {
                    send(work, bill)
                    assertEquals(CHECK_AGAIN, q.issue)
                    assertNull(work.entryStep)
                    q.cancel()
                }
                for (text in listOf("How many Prints are in stock?", question.replace("three", "eleven"))) {
                    val answer = checked(work, text)
                    assertNull(answer.followUp)
                    q.close()
                    assertNull(work.recentQuestion)
                    refused()
                }
                checked(work)
                q.cancel()
                refused()
                checked(work)
                q.close()
                work.endConversation()
                refused()
                checked(work)
                q.close()
                send(work, "Show memory")
                refused()
                checked(work)
                q.close()
                refusedAfterRestart(store)
                assertEquals(invoices, store.get(invoices.id))
                assertEquals(before, store.get(first.id))
                assertTrue(prefs.all.isEmpty())
            }
        }
    }

    private suspend fun CoroutineScope.refusedAfterRestart(store: AppStore) {
        val fresh = workspace(store)
        send(fresh, bill)
        assertEquals(CHECK_AGAIN, fresh.questions.issue)
        assertNull(fresh.entryStep)
    }

    @Test fun recheckInventoryAfterAnEditEvenWhenTheSameAmountRemainsAvailable() {
        AppStore(context, null).use { store ->
            val invoices = store.create(orders)
            val first = store.create(stock)
            store.act(AppCall(first.id, 1, "insert", line))
            runBlocking {
                val work = workspace(store)
                checked(work)
                work.questions.close()
                store.act(AppCall(first.id, 1, "insert", line + ("item" to "Cards")))
                send(work, bill)
                assertTrue(work.error.orEmpty().contains("Inventory changed"))
                assertNull(work.entryStep)
                assertNull(work.recentQuestion)
                checked(work)
                work.questions.close()
                store.edit(first.id, 1, stock.copy(layout = "compact"))
                send(work, bill)
                assertNotNull(work.error)
                assertNull(work.entryStep)
                assertEquals(invoices, store.get(invoices.id))
            }
        }
    }

    @Test fun fiveMinuteLimitAppliesAtHandoffReviewAndSave() {
        AppStore(context, null).use { store ->
            val invoices = store.create(orders)
            val first = store.create(stock)
            val before = store.act(AppCall(first.id, 1, "insert", line))
            runBlocking {
                val work = workspace(store)
                for (stage in 0..2) {
                    checked(work)
                    work.questions.close()
                    if (stage == 0) time += 5.minutes
                    send(work, bill)
                    if (stage == 0) {
                        assertEquals(CHECK_AGAIN, work.questions.issue)
                        assertNull(work.entryStep)
                    } else {
                        val choice = (work.entryStep as EntryStep.Choose).options.single()
                        if (stage == 1) time += 5.minutes
                        work.reviewEntry(choice)
                        settled()
                        if (stage == 2) {
                            val draft = (work.entryStep as EntryStep.Review).draft
                            time += 5.minutes
                            work.saveEntry(draft)
                            settled()
                        }
                        assertEquals(CHECK_AGAIN, work.error)
                    }
                    work.endConversation()
                    assertEquals(invoices, store.get(invoices.id))
                    assertEquals(before, store.get(first.id))
                }
            }
        }
    }
}
