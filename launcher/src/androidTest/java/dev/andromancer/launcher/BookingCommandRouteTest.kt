package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** These controls use the same Workspace API as Personal 0.21. */
class BookingCommandRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock = Clock.fixed(Instant.parse("2028-02-28T08:30:00Z"), ZoneOffset.UTC)

    private fun checkHome(input: String, expectedReview: Boolean) {
        AppStore(context, null).use { db ->
            val before = db.create(localDefinition(BOOK_EXAMPLE))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context, clock = clock) { _, _ ->
                    throw AssertionError("A booking command must stay out of model input")
                }
                suspend fun settle() {
                    val pending = coroutineContext.job.children.toList()
                    withTimeout(5_000) { pending.joinAll() }
                }
                settle()
                work.phone = PhoneModel.QWEN3
                assertTrue("Booking requests must stay out of app search", work.submitCommand(input))
                settle()
                val q = work.questions
                assertNotNull("Open the local request screen", q.step)
                if (expectedReview) {
                    assertNull("Review the lookup before reading the book", q.issue)
                    assertNotSame(QuestionStep.Entry, q.step)
                    assertFalse(q.step is QuestionStep.Result)
                } else {
                    assertSame(QuestionStep.Entry, q.step)
                    assertNotNull(q.issue)
                }
                assertTrue(q.localOnly)
                work.endConversation()
                assertNull(q.step)
                assertNull(work.recentQuestion)
            }
            assertEquals(listOf(before), db.all())
        }
    }

    @Test fun createReachesAReviewWithoutSendingNamesToSearch() =
        checkHome("Book a haircut for Sarah at 3 pm", true)

    @Test fun moveReachesAReviewEvenWhenThereAreNoMatches() =
        checkHome("Move Sarah’s appointment to Thursday", true)

    @Test fun cancelRequiresAReviewBeforeLookingForSarah() =
        checkHome("Cancel Sarah’s appointment", true)

    @Test fun editRequiresAReviewBeforeLookingUpTheCurrentFee() =
        checkHome("Change Sarah’s appointment fee to 35.50", true)

    @Test fun orphanedReferenceCannotReachAppSearchOrChooseAVisit() =
        checkHome("Cancel it", false)

    @Test fun aStartThatAlreadyPassedIsNotOfferedAsAnOpening() {
        AppStore(context, null).use { db ->
            val before = db.create(localDefinition(BOOK_EXAMPLE))
            val elapsed = Clock.fixed(Instant.parse("2028-02-28T10:00:01Z"), ZoneOffset.UTC)
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context, clock = elapsed)
                suspend fun settle() {
                    val pending = coroutineContext.job.children.toList()
                    withTimeout(5_000) { pending.joinAll() }
                }
                settle()
                val q = work.questions
                assertTrue(work.submitCommand("Is 10 am free today?"))
                settle()
                q.allowOnce(q.step as QuestionStep.AppointmentReview)
                settle()
                val answer = (q.step as QuestionStep.AppointmentResult).answer
                assertEquals("A new booking cannot start one second in the past", false, answer.free)
                q.close()
                assertTrue(work.submitCommand("When is my next opening?"))
                settle()
                q.allowOnce(q.step as QuestionStep.AppointmentReview)
                settle()
                assertEquals(615, (q.step as QuestionStep.AppointmentResult).answer.next)
            }
            assertEquals(before, db.get(before.id))
        }
    }
}
