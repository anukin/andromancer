package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Use only the public-to-module entry points shared with Personal 0.20. */
class AppointmentQuestionRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun checkHome(input: String, expectedMeasure: String?) {
        AppStore(context, null).use { db ->
            val book = db.create(localDefinition(BOOK_EXAMPLE))
            runBlocking {
                var calls = 0
                val work = Workspace(db, this, PreferenceMemory(context), null, context) { model, prompt ->
                    calls++
                    assertEquals(PhoneModel.QWEN3, model)
                    assertFalse(prompt.contains(book.definition.title))
                    expectedMeasure ?: throw AssertionError("Never forward unsupported requests")
                }
                suspend fun settle() {
                    val jobs = coroutineContext.job.children.toList()
                    withTimeout(5_000) { jobs.joinAll() }
                }
                settle()
                work.phone = PhoneModel.QWEN3
                assertTrue("This request must never fall through to app search", work.submitCommand(input))
                settle()
                val questions = work.questions
                assertNotNull("Open the local question screen", questions.step)
                if (expectedMeasure != null) {
                    assertNull("This question should reach review", questions.issue)
                    assertEquals("Classify the calculation once on the selected phone model", 1, calls)
                    assertFalse(questions.localOnly)
                    assertNotSame(QuestionStep.Entry, questions.step)
                    assertFalse("Await one approval", questions.step is QuestionStep.Result)
                } else {
                    assertEquals(0, calls)
                    assertSame(QuestionStep.Entry, questions.step)
                    assertNotNull(questions.issue)
                }
                work.endConversation()
                assertNull(questions.step)
                assertNull(work.recentQuestion)
            }
            assertEquals(listOf(book), db.all())
        }
    }

    @Test fun tomorrowCountReachesReview() =
        checkHome("How many appointments do I have tomorrow?", "count")

    @Test fun nextStartCannotEscapeToSearch() =
        checkHome("When is my next appointment?", "next")

    @Test fun unsupportedCustomerRequestsAreRejectedLocally() =
        checkHome("Send my appointments tomorrow to Sarah", null)
}
