package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QuestionApprovalTest {
    private val app = SavedDesign(8, 3, expenseTracker())
    private val day = LocalDate.of(2025, 6, 1)
    private val question = "How much did I spend this week?"

    private fun CoroutineScope.flow(
        designs: () -> List<SavedDesign> = { listOf(app) },
        read: (RecordPermit) -> Aggregate = { error("Read without approval") },
        predict: suspend (PhoneModel, String) -> String = { _, _ -> error("Unexpected model request") },
    ) = RecordQuestions(this, designs, { DayOfWeek.SUNDAY }, read, predict, { day })

    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun approvingAChartNeverAuthorizesACustomerNameEvenForTheSameAppAndTimeRange() {
        val source = SavedDesign(2, 4, parseForm(PAYMENT_INVOICE))
        val chart = "Show monthly revenue as a chart"
        val customer = "Which customer generated the most revenue?"
        runBlocking {
            val calls = mutableListOf<String>()
            val reads = mutableListOf<QuestionMeasure>()
            val q = flow(designs = { listOf(source) }, predict = { _, prompt ->
                calls.add(prompt)
                if (prompt == reportPrompt(chart)) "monthly_billing|all" else "top_customer|all"
            }, read = { permit ->
                val query = permit.consume()
                assertEquals(source, query.source)
                reads.add(query.intent.measure)
                val key = if (query.intent.measure == QuestionMeasure.MONTHLY_BILLING) "2024-02" else "Maple"
                Aggregate(1, "45.29", listOf(ReportItem(key, 1, "45.29")))
            })
            q.start(chart, PhoneModel.QWEN3)
            settled()
            val first = q.step as QuestionStep.Review
            assertTrue(reads.isEmpty())
            q.allowOnce(first)
            settled()
            val result = (q.step as QuestionStep.Answer).result
            assertEquals("2024-02", result.items.single().label)
            assertFalse(result.toString().contains("Maple"))
            q.start(customer, PhoneModel.QWEN3)
            settled()
            val next = q.step as QuestionStep.Review
            q.allowOnce(first)
            settled()
            assertSame(next, q.step)
            assertEquals(listOf(QuestionMeasure.MONTHLY_BILLING), reads)
            q.allowOnce(next)
            settled()
            assertEquals("Maple", (q.step as QuestionStep.Answer).result.items.single().label)
            assertEquals(listOf(QuestionMeasure.MONTHLY_BILLING, QuestionMeasure.TOP_CUSTOMER), reads)
            assertEquals(listOf(reportPrompt(chart), reportPrompt(customer)), calls)
            for (privateText in listOf("Maple", "45.29", "2024-02", source.definition.title, "payment_status")) {
                assertFalse(calls.any { it.contains(privateText) })
            }
            q.close()
            assertNull(q.step)
            assertEquals("", q.text)
        }
    }

    @Test fun editingCancellingAndRepeatingTheSameQuestionNeverReuseApproval() {
        runBlocking {
            val reads = AtomicInteger()
            val q = flow(read = {
                reads.incrementAndGet()
                assertEquals(day..day, it.consume().dates)
                Aggregate(1, "0.00")
            })
            q.start(question, null)
            settled()
            val initial = q.step as QuestionStep.Review
            q.revise()
            assertEquals(question, q.text)
            q.allowOnce(initial)
            assertSame(QuestionStep.Entry, q.step)
            q.propose()
            settled()
            val second = q.step as QuestionStep.Review
            assertNotSame(initial, second)
            q.close()
            q.allowOnce(second)
            assertNull(q.step)
            q.start(question, null)
            settled()
            val third = q.step as QuestionStep.Review
            q.allowOnce(initial)
            q.allowOnce(second)
            assertSame(third, q.step)
            assertEquals(0, reads.get())
            q.allowOnce(third)
            q.allowOnce(third)
            settled()
            q.allowOnce(third)
            assertEquals(1, reads.get())
            assertEquals(Aggregate(1, "0.00"), (q.step as QuestionStep.Answer).result)
            q.start(question, null)
            settled()
            assertTrue(q.step is QuestionStep.Review)
            assertEquals(1, reads.get())
        }
    }

    @Test fun aLateModelCallbackCannotReplaceANewReviewOrLoadItsCatalog() {
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val lookups = AtomicInteger()
            val q = flow(designs = { lookups.incrementAndGet(); listOf(app) }, predict = { _, _ ->
                entered.complete(Unit)
                withContext(NonCancellable) { withTimeout(5_000) { release.await() } }
                "expenses|this_week"
            })
            q.start(question, PhoneModel.DROID)
            withTimeout(5_000) { entered.await() }
            assertTrue(q.step is QuestionStep.Planning)
            q.close()
            q.start("How many entries yesterday?", null)
            release.complete(Unit)
            settled()
            assertEquals(1, lookups.get())
            val review = q.step as QuestionStep.Review
            assertEquals(QuestionMeasure.COUNT, review.selected?.intent?.measure)
            assertEquals(QuestionPeriod.YESTERDAY, review.selected?.intent?.period)
            assertNull(q.model)
            assertNull(q.issue)
        }
    }

    @Test fun closingDuringADatabaseHandoffRevokesThePermitAndSuppressesLateAnswers() {
        runBlocking {
            val entered = CompletableDeferred<RecordPermit>()
            val release = CountDownLatch(1)
            val q = flow(read = { permit ->
                entered.complete(permit)
                check(release.await(5, TimeUnit.SECONDS))
                Aggregate(1, "814.02")
            })
            q.start(question, null)
            settled()
            q.allowOnce(q.step as QuestionStep.Review)
            val grant = withTimeout(5_000) { entered.await() }
            try {
                assertTrue(q.step is QuestionStep.Reading)
                q.close()
                assertThrows(IllegalArgumentException::class.java) { grant.consume() }
            } finally {
                release.countDown()
            }
            settled()
            assertNull(q.step)
            assertEquals("", q.text)
            assertNull(q.issue)
        }
    }

    @Test fun mismatchedPeriodNeedsDeliberateFallbackAndStillRequiresApproval() {
        runBlocking {
            val lookups = AtomicInteger()
            val q = flow(designs = { lookups.incrementAndGet(); listOf(app) },
                predict = { _, _ -> "expenses|all" })
            q.start(question, PhoneModel.QWEN3)
            settled()
            assertEquals(0, lookups.get())
            assertSame(QuestionStep.Entry, q.step)
            assertTrue(q.issue.orEmpty().contains("dates"))
            assertEquals(PhoneModel.QWEN3, q.model)
            q.useRules()
            assertNull(q.model)
            assertNull(q.issue)
            q.propose()
            settled()
            assertEquals(1, lookups.get())
            assertEquals(QuestionPeriod.THIS_WEEK, (q.step as QuestionStep.Review).selected?.intent?.period)
        }
    }
}
