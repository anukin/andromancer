package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QuestionFollowUpTest {
    private val march = LocalDate.of(2024, 3, 3)
    private val expenses = SavedDesign(12, 2, expenseTracker())
    private val jobs = SavedDesign(23, 4, parseForm(
        "Job log|log|received:date,completed:date,fee:decimal,cost:decimal|sum(fee) sum(cost)|-"))
    private val bills = SavedDesign(34, 5, parseForm(
        "Private invoices|log|client:text,item:text,date:date,qty:decimal,price:decimal|product(qty,price)|pdf(client)"))

    private suspend fun CoroutineScope.settle() {
        val requests = coroutineContext.job.children.toList()
        withTimeout(5_000) { requests.joinAll() }
    }

    private fun job(received: String, completed: String, fee: String): Record =
        mapOf("received" to received, "completed" to completed, "fee" to fee, "cost" to "500.00")

    @Test fun parsesOnlyOneCompleteRelativePeriodAndRoutesAmbiguousFollowUpsLocally() {
        val cases = mapOf(
            "What about last month?" to QuestionPeriod.LAST_MONTH,
            "Please, what about last month?" to QuestionPeriod.LAST_MONTH,
            "And this week?" to QuestionPeriod.THIS_WEEK,
            "What about this year?" to QuestionPeriod.THIS_YEAR,
            "And all time?" to QuestionPeriod.ALL,
            "   HOW ABOUT THE PREVIOUS CALENDAR WEEK?   " to QuestionPeriod.LAST_WEEK,
            "Same for yesterday?" to QuestionPeriod.YESTERDAY,
            "For today?" to QuestionPeriod.TODAY,
            "And year to date?" to QuestionPeriod.THIS_YEAR,
        )
        for ((input, period) in cases) {
            assertTrue(input, looksLikeQuestionFollowUp(input))
            assertEquals(input, period, questionFollowUpPeriod(input))
        }
        for (input in listOf("What about the other one?", "And last month or today?", "Last month or today?", "And next month?",
            "What about last month for Maple?", "And this week, then delete them?", "And all time before March?",
            "Last month for Reed?", "Prior year except December?")) {
            assertTrue(input, looksLikeQuestionFollowUp(input))
            assertThrows(input, IllegalArgumentException::class.java) { questionFollowUpPeriod(input) }
        }
        for (input in listOf("How many entries today?", "What is the total this month?", "Today, how much did I invoice?",
            "Last month, how many entries were there?", "Add milk", "Show memory")) {
            assertFalse(input, looksLikeQuestionFollowUp(input))
        }
    }

    @Test fun approvedSumKeepsTheChosenAppMetricAndDateThroughHomeAndAllTime() = runBlocking {
        var date = march
        var rows = listOf(job("2024-03-02", "2024-03-02", "9.50"))
        val prompts = mutableListOf<String>()
        val reads = mutableListOf<RecordQuery>()
        var home: QuestionContext? = null
        val q = RecordQuestions(this, { listOf(jobs.copy(id = 24), jobs) }, { DayOfWeek.MONDAY }, { permit ->
            val query = permit.consume()
            reads.add(query)
            query.aggregate(rows)
        }, { _, prompt -> prompts.add(prompt); "sum|this_month" }, { date }, onFollowUp = { home = it })
        val initial = "What is the total this month?"
        q.start(initial, PhoneModel.QWEN3)
        settle()
        val choice = q.step as QuestionStep.Review
        q.select(choice, choice.options.choices.single {
            it.source == jobs && it.metric.args == listOf("fee") && it.dateField == "completed"
        })
        val first = q.step as QuestionStep.Review
        assertTrue(reads.isEmpty())
        q.allowOnce(first)
        settle()
        assertEquals("9.50", (q.step as QuestionStep.Answer).result.value)
        q.close()
        val context = requireNotNull(home)
        assertEquals(jobs, context.source)
        assertEquals("Total fee", context.calculation)
        assertNull(q.step)
        assertEquals("", q.text)

        date = LocalDate.of(2024, 4, 1)
        q.start("What about last month?", PhoneModel.QWEN3, context)
        settle()
        val lastMonth = q.step as QuestionStep.Review
        assertEquals(1, lastMonth.options.choices.size)
        val reviewed = requireNotNull(lastMonth.selected)
        assertEquals(jobs, reviewed.source)
        assertEquals(first.selected?.metric, reviewed.metric)
        assertEquals(first.selected?.intent?.copy(period = QuestionPeriod.LAST_MONTH), reviewed.intent)
        assertEquals(mapOf("from.completed" to "2024-03-01", "to.completed" to "2024-03-31"), reviewed.filters())
        q.allowOnce(first)
        assertSame(lastMonth, q.step)
        assertEquals(1, reads.size)
        rows = rows + job("2024-02-28", "2024-03-31", "0.50") + job("2024-03-03", "2024-04-01", "500.00")
        q.allowOnce(lastMonth)
        q.allowOnce(lastMonth)
        settle()
        var answer = q.step as QuestionStep.Answer
        assertEquals(Aggregate(2, "10.00"), answer.result)
        assertEquals(listOf(first.selected, reviewed), reads)

        q.askAnother(answer)
        q.edit("And all time?")
        q.propose()
        settle()
        val allTime = q.step as QuestionStep.Review
        assertEquals(emptyMap<String, String>(), allTime.selected?.filters())
        q.allowOnce(allTime)
        settle()
        answer = q.step as QuestionStep.Answer
        assertEquals(Aggregate(3, "510.00"), answer.result)
        q.askAnother(answer)
        q.edit("And this week?")
        q.propose()
        settle()
        val thisWeek = q.step as QuestionStep.Review
        assertEquals(3, reads.size)
        assertEquals(mapOf("from.completed" to "2024-04-01", "to.completed" to "2024-04-01"),
            thisWeek.selected?.filters())
        q.allowOnce(thisWeek)
        settle()
        assertEquals(Aggregate(1, "500.00"), (q.step as QuestionStep.Answer).result)
        assertEquals(listOf(questionPrompt(initial)), prompts)
        for (privateText in listOf("Job log", "completed", "9.50", "510.00", "What about", "And this")) {
            assertFalse(prompts.single().contains(privateText))
        }
    }

    @Test fun invoiceFollowUpIgnoresNewPreferencesAndExpensesKeepTheirCategory() = runBlocking {
        var preferences = 0
        val second = bills.copy(id = 35)
        val q = RecordQuestions(this, { listOf(second, bills, expenses) }, { DayOfWeek.SUNDAY }, { permit ->
            permit.consume()
            Aggregate(0, null)
        }, { _, _ -> error("Unexpected model request") }, { march }, preferredInvoice = {
            preferences++
            InvoiceTarget(if (preferences == 1) bills.id else second.id, bills.revision)
        })
        q.start("How much did I invoice this month?", null)
        settle()
        val initial = q.step as QuestionStep.Review
        assertEquals(bills, initial.selected?.source)
        q.allowOnce(initial)
        settle()
        q.askAnother(q.step as QuestionStep.Answer)
        q.edit("And this week?")
        q.propose()
        settle()
        val repeat = (q.step as QuestionStep.Review).selected
        assertEquals(bills, repeat?.source)
        assertEquals(initial.selected?.metric, repeat?.metric)
        assertEquals(mapOf("from.date" to "2024-03-03", "to.date" to "2024-03-03"), repeat?.filters())
        assertEquals(1, preferences)

        q.start("How much did I spend on coffee this month?", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        q.askAnother(q.step as QuestionStep.Answer)
        q.edit("What about all time?")
        q.propose()
        settle()
        assertEquals(mapOf("eq.category" to "coffee"), (q.step as QuestionStep.Review).selected?.filters())
        q.revise()
        q.edit("What about last month for rent?")
        q.propose()
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertTrue(q.issue.orEmpty().contains("one date range"))
    }

    @Test fun staleUndatedAndAmbiguousBindingsRefuseBeforeReviewWithoutSubstitution() = runBlocking {
        val undated = SavedDesign(45, 1, parseForm("Numbers|log|amount:decimal|sum(amount)|-"))
        var sources = listOf(jobs)
        var reads = 0
        val q = RecordQuestions(this, { sources }, { DayOfWeek.MONDAY }, { permit ->
            reads++
            permit.consume()
            Aggregate(0, null)
        }, { _, _ -> error("Follow-up reached the model") }, { march })
        q.start("How many entries all time?", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        val context = requireNotNull((q.step as QuestionStep.Answer).followUp)
        q.start("And last month?", PhoneModel.QWEN3, context)
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertTrue(q.issue.orEmpty().contains("did not choose a date field"))

        for (catalog in listOf(listOf(jobs.copy(id = 99)), listOf(jobs.copy(revision = 5)),
            listOf(jobs.copy(definition = jobs.definition.copy(title = "Changed"))))) {
            sources = catalog
            q.start("What about all time?", PhoneModel.QWEN3, context)
            settle()
            assertSame(QuestionStep.Entry, q.step)
            assertTrue(q.issue.orEmpty().contains("previous app changed"))
        }
        assertEquals(1, reads)

        sources = listOf(undated)
        q.start("How many entries all time?", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        q.askAnother(q.step as QuestionStep.Answer)
        q.edit("And this year?")
        q.propose()
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertTrue(q.issue.orEmpty().contains("no matching date field"))
        assertEquals(2, reads)
    }

    @Test fun unsupportedReportUnapprovedQuestionAndExpiredContextCannotBeFollowed() = runBlocking {
        val clock = TestTimeSource()
        var reads = 0
        var home: QuestionContext? = null
        val q = RecordQuestions(this, { listOf(bills) }, { DayOfWeek.MONDAY }, { permit ->
            reads++
            permit.consume()
            Aggregate(0, null)
        }, { _, _ -> error("Follow-up reached the model") }, { march }, followUpTime = clock, onFollowUp = { home = it })
        q.start("Show monthly revenue as a chart", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        val report = q.step as QuestionStep.Answer
        assertNull(report.followUp)
        q.askAnother(report)
        q.edit("And this week?")
        q.propose()
        settle()
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)

        q.start("How many entries today?", null)
        settle()
        q.close()
        assertNull(home)
        q.start("How many entries today?", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        val first = q.step as QuestionStep.Answer
        q.close()
        val context = requireNotNull(home)
        clock += 4.minutes
        q.start("And this year?", PhoneModel.QWEN3, context)
        settle()
        val review = q.step as QuestionStep.Review
        clock += 1.minutes
        assertNull(first.followUp)
        q.allowOnce(review)
        assertSame(QuestionStep.Entry, q.step)
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)
        q.start("And this year?", PhoneModel.QWEN3, context)
        settle()
        assertSame(QuestionStep.Entry, q.step)
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)
        assertEquals(2, reads)
    }

    @Test fun editingAndCancellingContextualReviewsInvalidateTheirApproval() = runBlocking {
        var handoff: CompletableDeferred<RecordPermit>? = null
        val released = CountDownLatch(1)
        var exported: QuestionContext? = null
        val q = RecordQuestions(this, { listOf(expenses) }, { DayOfWeek.MONDAY }, { permit ->
            val pending = handoff
            if (pending == null) permit.consume() else {
                pending.complete(permit)
                check(released.await(5, TimeUnit.SECONDS))
            }
            Aggregate(0, null)
        }, { _, _ -> error("Follow-up reached the model") }, { march }, onFollowUp = { exported = it })
        q.start("How many entries today?", null)
        settle()
        q.allowOnce(q.step as QuestionStep.Review)
        settle()
        q.askAnother(q.step as QuestionStep.Answer)
        q.edit("And last month?")
        q.propose()
        settle()
        val edited = q.step as QuestionStep.Review
        q.revise()
        q.allowOnce(edited)
        assertSame(QuestionStep.Entry, q.step)
        q.propose()
        settle()
        val cancelled = q.step as QuestionStep.Review
        val readStarted = CompletableDeferred<RecordPermit>()
        handoff = readStarted
        q.allowOnce(cancelled)
        val permit = withTimeout(5_000) { readStarted.await() }
        try {
            q.cancel()
            assertThrows(IllegalArgumentException::class.java) { permit.consume() }
        } finally {
            released.countDown()
        }
        settle()
        q.allowOnce(cancelled)
        assertNull(q.step)
        assertNull(exported)
        q.start("And this year?", PhoneModel.QWEN3)
        settle()
        assertEquals(NO_QUESTION_FOLLOW_UP, q.issue)
    }
}
