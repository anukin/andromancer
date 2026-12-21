package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessAnalyticsTest {
    private val base = "Create a studio management app. Track clients and visits with a fee. Keep invoices. "

    private fun design(query: String) = requireNotNull(BusinessBuilder(base + query).draft?.design) { query }

    @Test fun defaultsUseAnExplicitStatusAndKeepIssuedAmountsSeparate() {
        val raw = design("Add a dashboard.")
        val charts = raw.linked!!.charts
        assertEquals(listOf("Weekly totals", "Entries by status", "Invoices by owner"), charts.map { it.name })
        assertEquals("completed", charts.first().filter?.operand)
        assertEquals(ChartMetric.COUNT, charts[1].metric)
        assertNull(charts[1].filter)
        assertEquals(ChartGroup.ROOT, charts.last().group)
        assertEquals(LinkedLevel.DETAILS, charts.last().level)
        assertNull(charts.last().filter)
        val encoded = encodeDefinition(raw)
        assertTrue(encoded.contains("\"version\":12"))
        assertEquals(raw, parseDefinition(encoded))
        assertThrows(IllegalArgumentException::class.java) { parseDefinition(encoded.replace("\"version\":12", "\"version\":9")) }
        assertEquals(9, design("Show monthly earnings.").linked?.wireVersion)
    }

    @Test fun typedInsightsAreEditableAndTheModelCannotAddThem() {
        val spec = design("Show average fee, entries by client, invoices by client and monthly visits.").linked!!
        assertEquals(listOf(ChartMetric.COUNT, ChartMetric.COUNT, ChartMetric.SUM, ChartMetric.AVERAGE), spec.charts.map { it.metric })
        assertEquals(ChartGroup.MONTH, spec.charts.first().group)
        val plan = BusinessPlanner(readBusinessBrief(base))
        assertTrue(plan.brief.design(plan.interpret("Charts|Customers|Activities|category|service|-|AMOUNT"))
            .linked!!.charts.isEmpty())
        val raw = design("Show weekly invoices and weekly revenue.")
        val old = requireNotNull(raw.linked)
        assertEquals(listOf("fee", "amount"), old.charts.map { it.field })
        val changed = raw.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "fee", "billed"))
        assertEquals(listOf("billed", "amount"), changed.linked!!.charts.map { it.field })
    }

    @Test fun unsupportedConditionsAndTooManyChartsDoNotFallBackToDefaults() {
        for (phrase in listOf("Add a dashboard by postcode.", "Give me weekly profit.", "Show weekly refunds.",
            "Show yearly earnings.", "Show rolling weekly revenue.", "Show revenue last month.",
            "Show daily revenue, monthly revenue, weekly revenue, average fee and entries by status.",
            "Show weekly earnings and monthly retention.")) {
            val tool = BusinessBuilder(base + phrase)
            assertNotNull(phrase, tool.issue)
            assertNull(tool.draft)
        }
    }

    @Test fun nonpositiveResultsAreNotTurnedIntoPositiveBars() {
        val zero = ChartBucket("a", "A", "0.00", 1)
        val loss = ChartBucket("b", "B", "-1.00", 1)
        assertEquals(ChartStyle.TABLE, ChartResult("-1.00", 2, listOf(zero, loss)).displayStyle(ChartStyle.BARS))
        assertEquals(ChartStyle.BARS, ChartResult("0.00", 1, listOf(zero)).displayStyle(ChartStyle.BARS))
    }
}
