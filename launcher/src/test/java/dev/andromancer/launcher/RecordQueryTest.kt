package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RecordQueryTest {
    private val march = LocalDate.of(2024, 3, 3)
    private val mon = DayOfWeek.MONDAY
    private val bill = SavedDesign(1, 1, parseForm(
        "Bills|log|client:text,item:text,date:date,qty:decimal,price:decimal|product(qty,price)|pdf(client)"))
    private val expenses = SavedDesign(2, 1, localDefinition("Make an expense tracker"))

    private fun invoice(day: String, price: String, qty: String = "1.00"): Record =
        mapOf("client" to "Synthetic", "item" to "Job", "qty" to qty, "date" to day, "price" to price)

    private fun choices(vararg designs: SavedDesign, intent: RecordIntent) =
        recordQueries(designs.toList(), intent, march, mon)

    @Test fun previousPeriodsHandleLeapDaysYearBoundariesAndWeekPreference() {
        fun span(period: QuestionPeriod, today: LocalDate = march, start: DayOfWeek = mon) =
            period.dates(today, start)?.run { "${this.start}/$endInclusive" }
        assertEquals("2024-02-01/2024-02-29", span(QuestionPeriod.LAST_MONTH))
        assertEquals("2023-12-01/2023-12-31", span(QuestionPeriod.LAST_MONTH, LocalDate.of(2024, 1, 2)))
        assertEquals("2024-03-03/2024-03-03", span(QuestionPeriod.TODAY))
        assertEquals("2024-03-02/2024-03-02", span(QuestionPeriod.YESTERDAY))
        assertEquals("2024-02-26/2024-03-03", span(QuestionPeriod.THIS_WEEK))
        assertEquals("2024-02-19/2024-02-25", span(QuestionPeriod.LAST_WEEK))
        assertEquals("2024-02-25/2024-03-02", span(QuestionPeriod.LAST_WEEK, march, DayOfWeek.SUNDAY))
        assertEquals("2024-01-01/2024-03-03", span(QuestionPeriod.THIS_YEAR))
        assertEquals("2023-01-01/2023-12-31", span(QuestionPeriod.LAST_YEAR))
        assertEquals("2024-03-01/2024-03-03", span(QuestionPeriod.THIS_MONTH))
        assertNull(span(QuestionPeriod.ALL))
    }

    @Test fun invoiceUsesBothInclusiveEdgesAndRoundsOnceAcrossAllMatchingItems() {
        val query = choices(bill, expenses, intent = RecordIntent(QuestionMeasure.INVOICE, QuestionPeriod.LAST_MONTH))
            .choices.single()
        val data = listOf(invoice("2024-01-31", "50.00"), invoice("2024-02-01", "0.05", "0.10"),
            invoice("2024-02-29", "0.05", "0.10"), invoice("2024-03-01", "30.00"))
        assertEquals(Aggregate(2, "0.01"), query.aggregate(data))
        assertEquals(Aggregate(1, "0.00"), query.aggregate(listOf(invoice("2024-02-10", "0.00"))))
        assertEquals(Aggregate(0, null), query.aggregate(listOf(data.first(), data.last())))
        assertEquals(Aggregate(0, null), query.aggregate(emptyList()))
    }

    @Test fun undatedAppsCannotSilentlyBroadenToAllTimeOrUseADueDate() {
        val all = RecordIntent(QuestionMeasure.INVOICE, QuestionPeriod.ALL)
        val bounded = all.copy(period = QuestionPeriod.LAST_MONTH)
        for (column in listOf("", "due_date:date,")) {
            val other = bill.copy(definition = parseForm(
                "Bills|log|client:text,item:text," + column + "qty:decimal,price:decimal|product(qty,price)|pdf(client)"))
            val options = choices(other, intent = bounded)
            assertTrue(options.choices.isEmpty())
            assertTrue(options.missingDates)
            assertEquals(other, choices(other, intent = all).choices.single().source)
        }
    }

    @Test fun inventoryAndBrokenDefinitionsAreNotInvoiceSources() {
        val stock = SavedDesign(4, 1, parseForm(designExamples[3]))
        val wrong = SavedDesign(5, 1, parseForm(
            "Bills|log|client:text,item:text,qty:whole,price:decimal|product(qty,price)|pdf(item)"))
        val ask = RecordIntent(QuestionMeasure.INVOICE, QuestionPeriod.ALL)
        assertEquals(listOf(bill), choices(stock, bill, wrong, intent = ask).choices.map { it.source })
        assertTrue(choices(wrong, intent = ask.copy(measure = QuestionMeasure.SUM)).choices.isEmpty())
        assertTrue(choices(wrong, intent = ask.copy(measure = QuestionMeasure.COUNT)).choices.isEmpty())
    }

    @Test fun datesAndMeasuresNeedExplicitBindingAndMismatchesFailClosed() {
        val design = SavedDesign(5, 1, parseForm(
            "Jobs|log|received:date,completed:date,fee:decimal,hours:whole|sum(fee)|-"))
        val any = RecordIntent(QuestionMeasure.SUM, QuestionPeriod.THIS_MONTH)
        val options = choices(design, intent = any).choices
        assertEquals(4, options.size)
        val fees = choices(design, intent = any.copy(field = "fee")).choices
        assertEquals(setOf("received", "completed"), fees.map { it.dateField }.toSet())
        val query = fees.single { it.dateField == "received" }
        query.checkSource(design)
        for (tampered in listOf(query.copy(dateField = null), query.copy(dateField = "fee"),
            query.copy(metric = FormCatalog.metric("sum", listOf("hours"))),
            query.copy(intent = any.copy(category = "Private")))) {
            assertThrows(IllegalArgumentException::class.java) { tampered.checkSource(design) }
        }
        assertThrows(IllegalArgumentException::class.java) { query.checkSource(design.copy(revision = 2)) }
        val data = listOf(mapOf("received" to "2024-03-02", "completed" to "2024-03-04",
            "fee" to "9.95", "hours" to "5.00"))
        assertEquals(Aggregate(1, "9.95"), query.aggregate(data))
        assertEquals(Aggregate(0, null), fees.single { it.dateField == "completed" }.aggregate(data))
    }

    @Test fun categoryAndTimeAreConjunctiveAndBudgetIsNotAnExpense() {
        val plan = RecordIntent(QuestionMeasure.EXPENSES, QuestionPeriod.THIS_WEEK, category = "coffee")
        val answer = choices(expenses, bill, intent = plan).choices.single()
        fun expense(day: String, category: String) =
            mapOf("amount" to "123.45", "date" to day, "category" to category)
        val rows = listOf(expense("2024-02-29", "Coffee"), expense("2024-02-29", "Rent"),
            expense("2024-02-20", "Coffee"), expense("2024-03-04", "coffee"))
        assertEquals(Aggregate(1, "123.45"), answer.aggregate(rows))
        val budget = SavedDesign(3, 1, parseForm(designExamples[1]))
        val sum = RecordIntent(QuestionMeasure.SUM, QuestionPeriod.ALL)
        assertTrue(choices(budget, intent = sum.copy(field = "budget")).choices.isEmpty())
        assertEquals("amount", choices(budget, intent = sum).choices.single().metric.args.single())
        val count = choices(expenses, intent = RecordIntent(QuestionMeasure.COUNT, QuestionPeriod.ALL))
        assertEquals(Aggregate(4, "4"), count.choices.single().aggregate(rows))
    }

    @Test fun permitIsSingleUseAndRevocationIsFinal() {
        val query = choices(expenses, intent = RecordIntent(QuestionMeasure.COUNT, QuestionPeriod.ALL)).choices.single()
        val allowed = RecordPermit(query)
        assertEquals(query, allowed.consume())
        assertThrows(IllegalArgumentException::class.java) { allowed.consume() }
        val cancelled = RecordPermit(query)
        cancelled.revoke()
        assertThrows(IllegalArgumentException::class.java) { cancelled.consume() }
    }
}
