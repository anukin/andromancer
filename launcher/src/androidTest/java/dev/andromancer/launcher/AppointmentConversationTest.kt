package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AppointmentConversationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock = Clock.fixed(Instant.parse("2028-02-28T18:00:00Z"), ZoneOffset.UTC)
    private val tomorrow = LocalDate.now(clock).plusDays(1)

    private suspend fun CoroutineScope.settle() {
        val requests = coroutineContext.job.children.toList()
        withTimeout(5_000) { requests.joinAll() }
    }

    @Test fun homeReusesTheSelectedBookAcrossDaysWithoutReusingAccess() {
        AppStore(context, null).use { db ->
            val design = localDefinition(BOOK_EXAMPLE)
            val first = db.create(design)
            val (app, client) = db.changeBook(db.create(design), BookChange.Person(null, "Sarah Example", "Private note"))
            val active = db.changeBook(app, BookChange.Slot(null, client, tomorrow, 900, 45, "Haircut", 2550)).first
            runBlocking {
                var calls = 0
                val work = Workspace(db, this, PreferenceMemory(context), null, context, clock = clock) { _, prompt ->
                    calls++
                    assertEquals(appointmentPrompt("when is my next appointment"), prompt)
                    for (sensitive in listOf("Sarah", "Private note", "Haircut", "2550", "2028", design.title)) {
                        assertFalse(prompt.contains(sensitive, true))
                    }
                    "next"
                }
                settle()
                work.phone = PhoneModel.QWEN3
                assertTrue(work.submitCommand("Ask my apps: When is my next appointment?"))
                settle()
                val q = work.questions
                val picker = q.step as QuestionStep.AppointmentReview
                assertNull(picker.selected)
                assertEquals(setOf(first.id, active.id), picker.options.map { it.source.id }.toSet())
                q.select(picker, picker.options.single { it.source.id == active.id })
                q.allowOnce(q.step as QuestionStep.AppointmentReview)
                settle()
                val result = (q.step as QuestionStep.AppointmentResult).answer
                assertEquals(900, result.next)
                assertEquals(tomorrow, result.nextDay)
                q.close()
                assertEquals(active.design(), work.recentQuestion?.source)
                assertTrue(work.submitCommand("What about today?"))
                settle()
                val review = q.step as QuestionStep.AppointmentReview
                assertEquals(AppointmentQuery(active.design(), AppointmentMeasure.NEXT, tomorrow.minusDays(1)), review.selected)
                q.allowOnce(review)
                settle()
                assertNull((q.step as QuestionStep.AppointmentResult).answer.next)
                q.close()
                assertTrue(work.submitCommand("Tuesday"))
                settle()
                val closed = q.step as QuestionStep.AppointmentReview
                assertEquals(tomorrow, closed.selected?.day)
                work.endConversation()
                q.allowOnce(closed)
                assertNull(work.recentQuestion)
                assertNull(q.step)
                assertTrue(work.submitCommand("What about tomorrow?"))
                settle()
                assertSame(QuestionStep.Entry, q.step)
                assertNotNull(q.issue)
                assertEquals(1, calls)
                work.endConversation()
            }
            assertEquals(first, db.get(first.id))
            assertEquals(active, db.get(active.id))
        }
    }
}
