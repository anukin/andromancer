package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AppointmentQuestionsTest {
    private val today = LocalDate.of(2028, 2, 28)
    private val tomorrow = today.plusDays(1)
    private val studio = SavedDesign(5, 2, localDefinition(BOOK_EXAMPLE).copy(title = "Willow Studio"))
    private val other = studio.copy(id = 8)
    private val counter = SavedDesign(11, 1, localDefinition("Make a counter"))

    private suspend fun CoroutineScope.settle() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    @Test fun dayAndTimeAreLocalAndExplicit() = runBlocking {
        assertEquals(DayOfWeek.MONDAY, today.dayOfWeek)
        assertEquals(today, appointmentDay("Monday", today))
        assertEquals(today.plusDays(7), appointmentDay("Next Monday", today))
        assertEquals(tomorrow, appointmentDay("Tuesday", today))
        assertEquals(tomorrow, appointmentDay("2028-02-29", today))
        assertEquals(0, appointmentMinute("12 am"))
        assertEquals(720, appointmentMinute("12pm"))
        assertEquals(915, appointmentMinute("3:15 PM"))
        for (invalid in listOf("3", "03:14", "3:60pm", "13 pm", "24:00", "24:45", "0am", "3 pm utc")) {
            assertThrows(IllegalArgumentException::class.java) { appointmentMinute(invalid) }
        }
        val cases = listOf(
            "How many appointments do I have tomorrow?" to AppointmentQuery(studio, AppointmentMeasure.COUNT, tomorrow),
            "How many bookings are there?" to AppointmentQuery(studio, AppointmentMeasure.COUNT, today),
            "What time is my next appointment today?" to AppointmentQuery(studio, AppointmentMeasure.NEXT, today),
            "What time is my next appointment?" to AppointmentQuery(studio, AppointmentMeasure.NEXT, today, upcoming = true),
            "Tomorrow, when’s our next booking?" to AppointmentQuery(studio, AppointmentMeasure.NEXT, tomorrow),
            "What’s my next opening on Tuesday?" to AppointmentQuery(studio, AppointmentMeasure.FREE, tomorrow),
            "Is 3 pm free tomorrow?" to AppointmentQuery(studio, AppointmentMeasure.FREE, tomorrow, 900),
            "Am I free on 2028-02-29 at 15:30?" to AppointmentQuery(studio, AppointmentMeasure.FREE, tomorrow, 930),
            "What are today’s appointment fees?" to AppointmentQuery(studio, AppointmentMeasure.FEES, today),
            "How much did I earn from completed visits yesterday?" to
                AppointmentQuery(studio, AppointmentMeasure.FEES, today.minusDays(1)),
        )
        for ((words, expected) in cases) {
            assertTrue(words, looksLikeAppointmentQuestion(words))
            assertEquals(words, listOf(expected), planAppointments(words, today, listOf(studio, counter), null))
        }
    }

    @Test fun classifierOnlyReceivesTheWhitelistedCue() = runBlocking {
        var calls = 0
        val question = "Is 3:15 pm available tomorrow in Willow Studio?"
        val options = planAppointments(question, today, listOf(studio, counter, other)) { prompt ->
            calls++
            assertEquals(appointmentPrompt("is that time available"), prompt)
            assertTrue(prompt.contains("is that time available"))
            for (secret in listOf("Willow", "Studio", "tomorrow", "3:15", "15:15", "915", "2028", "#5")) {
                assertFalse(prompt.contains(secret, true))
            }
            "availability"
        }
        assertEquals(1, calls)
        assertEquals(listOf(studio, other), options.map { it.source })
        assertTrue(options.all { it.day == tomorrow && it.minute == 915 })
        for (wrong in listOf("next", "count", "unsupported", "availability\nfees", "availability|any", "")) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { planAppointments(question, today, listOf(studio)) { wrong } }
            }
        }
    }

    @Test fun unsupportedScopesNeverReachAModelOrGetBroadened() {
        for (question in listOf(
            "Send all appointments to Sarah", "How many appointments for Reed tomorrow?",
            "How many appointments tomorrow and Friday?", "How many bookings do I have next month?",
            "Is 3:45 pm or 4 pm available today?", "Is 3:10 pm free tomorrow?",
            "Is Sarah free at 3 pm?", "Is Sarah available tomorrow?", "When is Sarah's next visit?",
            "How many appointments on 2027-02-29?", "What’s my next appointment yesterday?",
            "What is my next opening on 0000-12-15?", "What are today's appointment fees in Willow?",
            "How many visits did Sarah have?", "Count appointments in Lap Counter",
            "How many appointments tomorrow and book one at 3?", "What are today's refunds on visits?",
            "When is my next booking in Willow Studio and email it?",
        )) {
            assertTrue(question, looksLikeAppointmentQuestion(question))
            assertThrows(question, IllegalArgumentException::class.java) {
                runBlocking { planAppointments(question, today, listOf(studio, counter)) { error("No model") } }
            }
        }
        for (command in listOf(BOOK_EXAMPLE, "Open Salon Bookings", "Make an appointment calendar",
            "Add book appointments to my task list", "Add to Notes: item=when is my next appointment",
            "What’s on the appointments list?", "How many entries this week?", "Increment Visits counter")) {
            assertFalse(command, looksLikeAppointmentQuestion(command))
        }
    }

    @Test fun reviewConsumesOneChoiceOneTimeAndRebindsOnlyThatSource() = runBlocking {
        val time = TestTimeSource()
        var books = listOf(studio, other, counter)
        var reads = 0
        var models = 0
        var now = today
        val q = RecordQuestions(this, { books }, { DayOfWeek.MONDAY }, { error("No report") },
            { _, _ -> models++; "availability" }, { now }, followUpTime = time,
            readAppointments = {
                reads++
                val query = it.consume()
                assertThrows(IllegalArgumentException::class.java) { it.consume() }
                AppointmentAnswer(query, 0, free = true)
            })
        q.start("Is 3 pm free today?", PhoneModel.QWEN3)
        settle()
        val all = q.step as QuestionStep.AppointmentReview
        assertNull(all.selected)
        q.allowOnce(all)
        q.select(all, all.options.first().copy())
        assertSame(all, q.step)
        q.select(all, all.options.last())
        val review = q.step as QuestionStep.AppointmentReview
        q.allowOnce(all)
        assertEquals(0, reads)
        q.allowOnce(review)
        q.allowOnce(review)
        settle()
        val result = q.step as QuestionStep.AppointmentResult
        assertEquals(other, result.answer.query.source)
        assertTrue(result.answer.free == true)
        assertEquals(1, reads)
        val previous = requireNotNull(result.followUp)
        q.askAnother(result)
        q.edit("What about tomorrow?")
        q.propose()
        settle()
        val next = q.step as QuestionStep.AppointmentReview
        assertEquals(AppointmentQuery(other, AppointmentMeasure.FREE, tomorrow, 900), next.selected)
        assertEquals(1, reads)
        assertEquals(1, models)
        q.allowOnce(next)
        settle()
        assertEquals(2, reads)
        assertTrue(q.step is QuestionStep.AppointmentResult)
        q.start("And Thursday?", PhoneModel.QWEN3, previous)
        settle()
        val expired = q.step as QuestionStep.AppointmentReview
        time += 5.minutes
        q.allowOnce(expired)
        assertSame(QuestionStep.Entry, q.step)
        assertNotNull(q.issue)
        q.start("Is 3 pm free tomorrow?", null)
        settle()
        val recent = q.step as QuestionStep.AppointmentReview
        q.select(recent, recent.options.first())
        now = tomorrow
        q.allowOnce(q.step as QuestionStep.AppointmentReview)
        assertSame(QuestionStep.Entry, q.step)
        assertNotNull(q.issue)
        val known = AppointmentFollowUp(requireNotNull(next.selected), time.markNow())
        books = listOf(studio, other.copy(revision = 7))
        q.start("And Friday?", PhoneModel.QWEN3, known)
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertNotNull(q.issue)
        assertEquals(1, models)
        assertEquals(2, reads)
        q.cancel()
        assertNull(q.previous)
        q.start("Thursday", PhoneModel.QWEN3, previous)
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)
        assertEquals(1, models)
        assertEquals(2, reads)
        q.cancel()
    }

    @Test fun modelMismatchOffersRulesAndCancellationInvalidatesTheReview() = runBlocking {
        val q = RecordQuestions(this, { listOf(studio) }, { DayOfWeek.MONDAY }, { error("No report") },
            { _, _ -> "fees" }, { today }, readAppointments = { error("No read") })
        q.start("When is my next appointment?", PhoneModel.QWEN3)
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertNotNull(q.issue)
        assertFalse(q.localOnly)
        q.useRules()
        q.propose()
        settle()
        val review = q.step as QuestionStep.AppointmentReview
        assertEquals(AppointmentMeasure.NEXT, review.selected?.measure)
        q.revise()
        q.allowOnce(review)
        assertSame(QuestionStep.Entry, q.step)
        q.edit("Show appointment notes for Sarah")
        q.propose()
        settle()
        assertNotNull(q.issue)
        assertTrue(q.localOnly)
        assertSame(QuestionStep.Entry, q.step)
        q.cancel()
    }
}
