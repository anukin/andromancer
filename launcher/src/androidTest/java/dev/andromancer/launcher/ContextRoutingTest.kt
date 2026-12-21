package dev.andromancer.launcher

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Only uses the existing Home command and review APIs so the same probes run on Personal 0.10 code. */
class ContextRoutingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = context.getSharedPreferences("period-" + System.nanoTime(), Context.MODE_PRIVATE)
    private val invoice = parseForm(DATED_INVOICE)
    private val now = LocalDate.now()
    private val request = "How much did I invoice last month?"

    private fun CoroutineScope.workspace(store: AppStore) =
        Workspace(store, this, PreferenceMemory(settings), null, context, InvoiceReminders(settings)) { _, _ ->
            throw AssertionError("A short follow-up must stay local")
        }

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private fun AppStore.add(app: SavedApp, date: LocalDate, price: String) {
        invoke(AppCall(app.id, 1, "insert", mapOf("customer" to "Reed", "job" to "Prints",
            "quantity" to "2", "price" to price, "date" to date.toString())))
    }

    @Test fun aSecondPeriodNeedsAFreshReviewOfTheSameAppEvenWithDuplicateTitles() {
        AppStore(context, null).use { store ->
            val source = store.create(invoice)
            val other = store.create(invoice)
            store.add(source, now.withDayOfMonth(1).minusDays(1), "5")
            store.add(other, now, "800")
            runBlocking {
                val work = workspace(store)
                settled()
                val q = work.questions
                assertTrue(work.submitCommand(request))
                settled()
                val choice = q.step as QuestionStep.Review
                assertNull(choice.selected)
                q.select(choice, choice.options.choices.single { it.source.id == source.id })
                val original = q.step as QuestionStep.Review
                q.allowOnce(original)
                settled()
                assertEquals(Aggregate(1, "10.00"), (q.step as QuestionStep.Answer).result)
                q.close()
                assertTrue("Home must handle a short follow-up", work.submitCommand("What about this month?"))
                settled()
                assertTrue("A follow-up must reopen review before another read", q.step is QuestionStep.Review)
                val fresh = q.step as QuestionStep.Review
                assertEquals(source.design(), fresh.selected?.source)
                assertEquals(now.withDayOfMonth(1)..now, fresh.selected?.dates)
                assertEquals(1, fresh.options.choices.size)
                q.allowOnce(original)
                assertSame(fresh, q.step)
                store.add(source, now, "7.50")
                q.allowOnce(fresh)
                settled()
                assertEquals(Aggregate(1, "15.00"), (q.step as QuestionStep.Answer).result)
                q.close()
                assertTrue(settings.all.isEmpty())
            }
        }
    }

    @Test fun aContextualQuestionWithoutAnApprovedAnswerCannotReachTheSelectedModel() {
        AppStore(context, null).use { store ->
            store.create(invoice)
            runBlocking {
                val work = workspace(store)
                settled()
                work.phone = PhoneModel.QWEN3
                assertTrue("Unbound contextual text must stay out of app search",
                    work.submitCommand("And last week?"))
                settled()
                assertSame(QuestionStep.Entry, work.questions.step)
                assertTrue(work.questions.issue.orEmpty().contains("full question"))
                assertNull(work.question)
                assertNull(work.entryStep)
            }
        }
    }
}
