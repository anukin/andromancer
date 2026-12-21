package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise Home's existing public command contract, including literal text that resembles a follow-up. */
class ContextBoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun probe(test: suspend CoroutineScope.(Workspace, AppStore) -> Unit) {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context) { _, _ ->
                    throw AssertionError("Unexpected model call")
                }
                work.phone = PhoneModel.QWEN3
                settled()
                test(work, db)
            }
        }
    }

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    @Test fun calendarFragmentsCannotFallThroughToAppSearch() = probe { work, _ ->
        for (text in listOf("Last month for Reed?", "Please, what about last month?", "And this year except January?",
            "For last week with Reed?", "How about yesterday?")) {
            assertTrue("Forwarded to app search: $text", work.submitCommand(text))
            settled()
            assertSame(text, QuestionStep.Entry, work.questions.step)
            assertNotNull(text, work.questions.issue)
            assertNull(work.entryStep)
            work.endConversation()
        }
    }

    @Test fun incompleteStockInvoicesCannotFallThroughToAppSearch() = probe { work, _ ->
        for (text in listOf("Invoice Reed 12.50 and deduct stock", "Bill them 35 total and deduct stock",
            "Invoice them at 10 each", "Invoice Reed 12 per item and deduct from stock")) {
            assertTrue("Forwarded to app search: $text", work.submitCommand(text))
            settled()
            assertSame(text, QuestionStep.Entry, work.questions.step)
            assertNotNull(text, work.questions.issue)
            assertNull(work.entryStep)
            work.endConversation()
        }
    }

    private fun mixed(clause: String) = probe { work, db ->
        val list = db.create(localDefinition("Make a shopping list"))
        assertTrue(work.submitCommand("Add milk and eggs"))
        settled()
        assertEquals(listOf("milk", "eggs"), db.get(list.id).data.items)
        assertTrue(work.submitCommand("Add sugar and $clause"))
        settled()
        assertEquals("Mixed command wrote to the list", listOf("milk", "eggs"), db.get(list.id).data.items)
        assertNull(work.entryStep)
        assertNull(work.question)
        assertNotNull(work.error)
    }

    @Test fun aDateFollowUpCannotBeAppendedAsTwoItems() = mixed("what about last month?")
    @Test fun aStockSaleCannotBeAppendedAsThreeItems() = mixed("bill them fifteen dollars each and deduct stock")

    @Test fun anExplicitJobDescriptionStillUsesTheOrdinaryInvoiceReview() = probe { work, db ->
        val invoice = db.create(parseForm(DATED_INVOICE))
        assertTrue(work.submitCommand("Invoice Reed for 3 Per Unit Inspection at 12.50 on 2026-02-14"))
        settled()
        assertTrue("Full invoice was not reviewed", work.entryStep is EntryStep.Choose)
        val option = (work.entryStep as EntryStep.Choose).options.single()
        assertEquals(invoice.design(), option.source)
        assertEquals("Per Unit Inspection", (option.request as EntryRequest.Invoice).job)
        assertNull(option.stock)
        assertEquals(invoice, db.get(invoice.id))
    }

    @Test fun aLiteralQuestionCanStillBeAListItem() = probe { work, db ->
        val list = db.create(localDefinition("Make a shopping list"))
        assertTrue(work.submitCommand("Add Do we have enough stock to my Shopping List"))
        settled()
        assertNull(work.error)
        assertNull(work.entryStep)
        assertEquals(listOf("Do we have enough stock"), db.get(list.id).data.items)
        assertNull(work.questions.step)
    }
}
