package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessIntentTest {
    private fun tool(words: String) = BusinessBuilder(
        "Create a business app. Track clients and appointments with a fee. Show $words."
    )
    private fun charts(words: String): List<LinkedChart> {
        val turn = tool(words)
        return requireNotNull(turn.draft?.design?.linked) { turn.issue ?: words }.charts
    }

    @Test fun countByServiceMeasuresAppointmentsAndIncludesTheRightRows() {
        val attendance = charts("appointment counts by service").single()
        assertEquals(ChartMetric.COUNT, attendance.metric)
        assertNull(attendance.field)
        assertEquals("service", attendance.groupField)
        assertNull(attendance.filter)
        val fees = charts("earnings by service").single()
        assertEquals(ChartMetric.SUM, fees.metric)
        assertEquals("fee", fees.field)
        assertEquals("completed", fees.filter?.operand)
    }

    @Test fun twoRequestsForOnePeriodBothReachTheReview() {
        val list = charts("weekly earnings and weekly appointments")
        assertEquals(listOf("SUM", "COUNT"), list.map { it.metric.name })
        assertEquals(listOf("WEEK", "WEEK"), list.map { it.group.name })
        assertEquals("completed", list.first().filter?.operand)
        assertNull(list.last().filter)
    }

    @Test fun combinedBreakdownsDoNotMasqueradeAsIndependentReports() {
        for (words in listOf("weekly earnings by service", "counts by customer per month",
            "monthly appointments by status", "sales by week by product", "weekly earnings per client")) {
            assertNotNull(words, tool(words).issue)
            assertNull(words, tool(words).draft)
        }
        assertEquals(2, charts("weekly earnings and amounts by service").size)
    }

    @Test fun anAverageIsNotReplacedByASumAndAnExtraGrandTotal() {
        val weekly = charts("weekly average fee").single()
        assertEquals("WEEK", weekly.group.name)
        assertEquals(ChartMetric.AVERAGE, weekly.metric)
        val grouped = charts("average fee by service").single()
        assertEquals(ChartMetric.AVERAGE, grouped.metric)
        assertEquals("service", grouped.groupField)
    }

    @Test fun dateTotalsAndStatusCountsCannotBorrowEachOthersFilter() {
        val (daily, monthly) = charts("daily completed appointments and monthly appointments")
        assertEquals("completed", daily.filter?.operand)
        assertNull(monthly.filter)
        assertEquals(listOf("FIELD", "MONTH"), listOf(daily.group.name, monthly.group.name))
    }
}
