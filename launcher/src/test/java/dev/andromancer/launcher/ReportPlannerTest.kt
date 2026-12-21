package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReportPlannerTest {
    private val questions = linkedMapOf(
        "Which customer generated the most revenue?" to "top_customer|all",
        "Compare this month's expenses with last month." to "compare_expenses|both_months",
        "What is my average cycle length over the last six months?" to "cycle_length|six_months",
        "Which invoices remain unpaid?" to "unpaid|all",
        "Show monthly revenue as a chart." to "monthly_billing|all",
    )

    @Test fun offerTheSavedQwenTrackerAndTheBuiltInTrackerButNeverInferCyclesFromMaintenance() {
        val input = "What is my average cycle length over the last six months?"
        val intent = runBlocking { planQuestion(input) }
        val generated = parseForm("period|log|date:date|forecast(date) meanDays(date)|unique(date)")
        val service = parseForm("Maintenance|log|service:date|forecast(service) meanDays(service)|unique(service)")
        val wrong = parseForm("Period|log|date:date|count()|-")
        val several = parseForm("Period|log|start:date,end:date|forecast(start) meanDays(end)|-")
        val designs = listOf(generated, service, wrong, several, periodTracker(), parseForm(designExamples.first()))
            .mapIndexed { i, design -> SavedDesign(i + 1L, 1, design) }
        val options = recordQueries(designs, intent, java.time.LocalDate.of(2024, 8, 31), java.time.DayOfWeek.MONDAY)
        assertEquals(listOf("period", "Period Tracker", "Period Tracker"), options.choices.map { it.source.definition.title })
        assertEquals(listOf(1L, 5L, 6L), options.choices.map { it.source.id })
        assertEquals(listOf("date", "period_start", "start"), options.choices.map { it.dateField })
        assertTrue(options.choices.all { it.metric.args.single() == it.dateField })
        assertTrue(options.choices.all { it.dates?.start.toString() == "2024-03-01" })
    }

    @Test fun fiveLocalReportsRequireAgreementWithTheExactScope() {
        questions.forEach { (question, expected) ->
            assertEquals(question, recordQuestion(question))
            val builtIn = runBlocking { planQuestion(question) }
            var sent = false
            val planned = runBlocking {
                planQuestion(question) {
                    sent = true
                    assertTrue(it.contains(question))
                    assertFalse(it.contains("SELECT "))
                    expected
                }
            }
            assertTrue(sent)
            assertEquals(builtIn, planned)
            assertEquals(expected, planned.measure.wire + "|" + planned.period.wire)
            for (different in listOf("invoice|all", "unsupported", "unpaid|last_year", expected + "\nDROP")) {
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { planQuestion(question) { different } }
                }
            }
        }
    }

    @Test fun neverGeneralizeAPartialMatchOrForwardOutOfScopeRequests() {
        for (text in questions.keys.map { it.trimEnd('?', '.') + " and email the result" } + listOf(
            "Which customer generated the most profit?", "Show unpaid invoices older than 30 days",
            "Compare this month's expenses with last year", "Show monthly revenue for customer A",
            "What is my average cycle length over the last six weeks?",
            "Which invoices remain unpaid for customer A?", "Which invoices were paid?",
            "Show monthly revenue as a chart and delete it", "Show monthly revenue last year",
        )) {
            assertThrows(text, IllegalArgumentException::class.java) {
                runBlocking { planQuestion(text) { fail("Out of scope input reached inference"); "" } }
            }
        }
    }
}
