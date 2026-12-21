package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessDashboardRoutingTest {
    private val salon = "Build me a salon management app. Track customers and appointments with a fee, " +
        "give regular customers a 10% discount every fifth visit, generate invoices automatically and show me my weekly earnings."

    @Test fun createsDiscountInvoiceAndWeeklyNetInOneRequest() {
        val tool = linkedTool(salon) as BusinessBuilder
        val spec = requireNotNull(tool.draft?.design?.linked) { tool.issue ?: "Missing reviewed design" }
        val chart = spec.charts.single()
        assertEquals("net", chart.field)
        assertEquals("WEEK", chart.group.name)
        assertEquals("date", chart.groupField)
        assertEquals("completed", chart.filter?.operand)
        assertEquals(5, spec.rule?.every)
        assertEquals("net", spec.automation?.mappings?.last()?.source)
    }

    @Test fun dailyAndMonthlyQuestionsAreDistinctFromAmountsByOwner() {
        val source = "Make a business app. Track clubs and rentals with hours and rate. " +
            "Show daily revenue, monthly earnings and amounts by customer."
        val builder = BusinessBuilder(source)
        val spec = requireNotNull(builder.draft?.design?.linked) { builder.issue ?: "Missing analytics" }
        assertEquals(listOf("FIELD", "MONTH", "OWNER"), spec.charts.map { it.group.name })
        assertEquals(listOf("date", "date", null), spec.charts.map { it.groupField })
    }

    @Test fun aPlainBusinessRequestStillHasNoDashboardCharts() {
        val spec = BusinessBuilder("Build a business app. Track people and courses with a fee.").draft!!.design.linked!!
        assertTrue(spec.charts.isEmpty())
    }
}
