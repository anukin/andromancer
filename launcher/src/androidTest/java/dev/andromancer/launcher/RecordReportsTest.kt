package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordReportsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = LocalDate.of(2024, 3, 12)
    private val billing = parseForm(PAYMENT_INVOICE)

    private fun query(app: SavedApp, measure: QuestionMeasure): RecordQuery =
        recordQueries(listOf(app.design()), RecordIntent(measure, requireNotNull(measure.reportPeriod)),
            now, DayOfWeek.MONDAY).choices.single()

    private fun AppStore.answer(app: SavedApp, measure: QuestionMeasure) =
        answer(RecordPermit(query(app, measure)))

    private fun AppStore.line(app: SavedApp, customer: String, day: String, price: String, status: String) {
        act(AppCall(app.id, 1, "insert", mapOf("customer" to customer, "date" to day,
            "job" to "Never disclose this note", "quantity" to "2", "price" to price,
            "payment_status" to status)))
    }

    @Test fun monthlyBillingUsesCalendarYearsAndOnlyReturnsTotalsForTheApprovedApp() {
        AppStore(context, null).use { store ->
            val a = store.create(billing)
            val b = store.create(billing)
            store.line(b, "Unrelated", "2024-02-10", "500", "paid")
            store.line(a, "Private", "2024-02-29", "1.25", "paid")
            store.line(a, "Another", "2023-02-28", "9.95", "unpaid")
            val permit = RecordPermit(query(a, QuestionMeasure.MONTHLY_BILLING))
            store.line(a, "Private", "2024-02-01", "2.30", "unpaid")
            val result = store.answer(permit)
            assertEquals(Aggregate(3, "27.00", listOf(ReportItem("2023-02", 1, "19.90"),
                ReportItem("2024-02", 2, "7.10"))), result)
            assertFalse(result.toString().contains("Private"))
            assertFalse(result.toString().contains("Another"))
            assertThrows(IllegalArgumentException::class.java) { store.answer(permit) }
        }
    }

    @Test fun exactCustomerIdentityTiesAndStatusFiltersKeepNotesAndPaidLinesPrivate() {
        AppStore(context, null).use { store ->
            val a = store.create(billing)
            val day = "2024-02-29"
            store.line(a, "First", day, "2", "Unpaid")
            store.line(a, "First", day, "2.10", "UNPAID")
            store.line(a, "first", day, "0.50", "pending")
            store.line(a, "Second", day, "4.10", "Paid")
            store.line(a, "Third", "2024-02-02", "0.05", "partly unpaid")
            val leaders = store.answer(a, QuestionMeasure.TOP_CUSTOMER)
            assertEquals(Aggregate(5, "8.20", listOf(ReportItem("First", 2, "8.20"),
                ReportItem("Second", 1, "8.20"))), leaders)
            val unpaid = store.answer(a, QuestionMeasure.UNPAID)
            assertEquals(Aggregate(2, "8.20", listOf(ReportItem("First", 2, "8.20", day))), unpaid)
            assertFalse(unpaid.toString().contains("Second"))
            assertFalse(unpaid.toString().contains("Never disclose"))
            assertFalse(leaders.toString().contains("Never disclose"))
            val original = store.get(a.id)
            val old = RecordPermit(query(a, QuestionMeasure.UNPAID))
            store.edit(a.id, 1, billing.copy(layout = "compact"))
            assertThrows(IllegalArgumentException::class.java) { store.answer(old) }
            assertEquals(original.data, store.get(a.id).data)
        }
    }

    @Test fun rankUsesExactProductsEvenWhenBothCustomersDisplayTheSameCent() {
        val design = parseForm("Studio|log|client:text,hours:decimal,rate:decimal|product(hours,rate)|pdf(client)")
        AppStore(context, null).use { store ->
            val app = store.create(design)
            for ((name, rate) in listOf("A" to "0.50", "B" to "0.51")) {
                store.act(AppCall(app.id, 1, "insert", mapOf("client" to name, "hours" to "0.01", "rate" to rate)))
            }
            assertEquals(Aggregate(2, "0.01", listOf(ReportItem("B", 1, "0.01"))),
                store.answer(app, QuestionMeasure.TOP_CUSTOMER))
        }
    }

    @Test fun comparisonExcludesTomorrowAndDoesNotInventAZeroForAnEmptyMonth() {
        AppStore(context, null).use { store ->
            val app = store.create(expenseTracker())
            fun spend(day: String, value: String) = store.act(AppCall(app.id, 1, "insert", mapOf(
                "date" to day, "category" to "Private", "amount" to value)))
            fun result() = store.answer(app, QuestionMeasure.COMPARE_EXPENSES)
            spend("2024-01-31", "100")
            spend("2024-03-13", "150")
            assertEquals("No matching entries", result().headline(QuestionMeasure.COMPARE_EXPENSES))
            spend("2024-02-29", "1.05")
            assertEquals(Aggregate(1, null, listOf(ReportItem("2024-02", 1, "1.05"),
                ReportItem("2024-03", 0, null))), result())
            spend("2024-03-01", "0.00")
            assertEquals("1.05 less", result().headline(QuestionMeasure.COMPARE_EXPENSES))
            spend("2024-03-12", "2.06")
            assertEquals(Aggregate(3, "1.01", listOf(ReportItem("2024-02", 1, "1.05"),
                ReportItem("2024-03", 2, "2.06"))), result())
            assertEquals("1.01 more", result().headline(QuestionMeasure.COMPARE_EXPENSES))
        }
    }

    @Test fun onlyIntervalsWithBothEndsInsideTheSixMonthWindowCount() {
        AppStore(context, null).use { store ->
            val app = store.create(periodTracker())
            val measure = QuestionMeasure.CYCLE_LENGTH
            fun mark(day: String) = store.act(AppCall(app.id, 1, "insert", mapOf(PERIOD_START to day)))
            mark("2023-09-12")
            mark("2024-03-13")
            mark("2024-03-12")
            assertEquals("Need two starts", store.answer(app, measure).headline(measure))
            mark("2024-01-15")
            mark("2024-02-13")
            assertEquals(Aggregate(3, "29"), store.answer(app, measure))
            assertEquals("29 days", store.answer(app, measure).headline(measure))
        }
    }

    @Test fun generatedTrackerCountsEachDistinctDayOnceAndNeverReturnsRawDates() {
        val generated = parseForm("period|log|date:date|forecast(date) meanDays(date)|-")
        AppStore(context, null).use { store ->
            val app = store.create(generated)
            val starts = listOf("2024-02-29", "2024-02-01", "2024-02-29")
            for (day in starts) store.act(AppCall(app.id, 1, "insert", mapOf("date" to day)))
            val answer = store.answer(app, QuestionMeasure.CYCLE_LENGTH)
            assertEquals(Aggregate(2, "28"), answer)
            assertFalse(starts.any { it in answer.toString() })
        }
    }

    @Test fun neverWidenAnApprovalBySwitchingRecipientScopePeriodOrAnUndeclaredStatus() {
        AppStore(context, null).use { store ->
            val app = store.create(billing)
            val other = store.create(parseForm(DATED_INVOICE))
            val unpaid = query(app, QuestionMeasure.UNPAID)
            for (invalid in listOf(unpaid.copy(source = other.design()),
                unpaid.copy(intent = unpaid.intent.copy(period = QuestionPeriod.LAST_MONTH)),
                unpaid.copy(intent = unpaid.intent.copy(category = "paid")),
                unpaid.copy(dateField = "job"), unpaid.copy(metric = FormCatalog.metric("count", emptyList())))) {
                assertThrows(IllegalArgumentException::class.java) { store.answer(RecordPermit(invalid)) }
            }
            assertEquals(Aggregate(0, null), store.answer(RecordPermit(unpaid)))
        }
    }
}
