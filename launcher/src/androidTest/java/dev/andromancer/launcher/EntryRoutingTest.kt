package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class EntryRoutingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun aPaymentRequestOpensALocalReviewAndDoesNotWriteBeforeConfirmation() {
        AppStore(context, null).use { store ->
            val app = store.create(parseForm(PAYMENT_INVOICE))
            val saved = store.act(AppCall(app.id, 1, "insert", mapOf("customer" to "Reed",
                "job" to "Prints", "date" to "2026-02-12", "quantity" to "3",
                "price" to "12.50", "payment_status" to "unpaid")))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context) { _, _ ->
                    throw AssertionError("A payment request must stay local")
                }
                settled()
                work.phone = PhoneModel.QWEN3
                assertTrue("Home did not handle the payment command",
                    work.submitCommand("Mark Reed's last invoice as paid"))
                settled()
                assertTrue(work.visible)
                assertNull(work.error)
                assertNull(work.questions.step)
                assertEquals(saved, store.get(app.id))
                work.home()
                assertEquals(saved, store.get(app.id))
            }
        }
    }

    @Test fun anOwedMoneyQuestionRequiresAnExplicitUnpaidStatusAndUserApproval() {
        AppStore(context, null).use { store ->
            val target = store.create(parseForm(PAYMENT_INVOICE))
            store.create(parseForm(DATED_INVOICE))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("Show me customers who still owe me money"))
                settled()
                val step = work.questions.step
                assertTrue("Expected a report review", step is QuestionStep.Review)
                val review = step as QuestionStep.Review
                val chosen = requireNotNull(review.selected)
                assertEquals(target.id, chosen.source.id)
                assertEquals(QuestionMeasure.UNPAID, chosen.intent.measure)
                assertEquals("unpaid", chosen.filters()["eq.payment_status"])
                assertNull(work.reply)
            }
        }
    }
}
