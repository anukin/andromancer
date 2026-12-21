package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedChartRequestTest {
    private val design = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val sales = "Chart Net by service as sum Visits.net by service where status is completed"
    private fun Definition.edit(command: String): Definition =
        editedLinkedDesign(linkedEditRequest(requireNotNull(linked), command))

    @Test fun addTwoChartsRenameTheirSharedSourceAndRemoveWithoutDataSchemaChanges() {
        val first = design.edit(sales)
        val count = "Chart Attendance as count Visits by status"
        val both = first.edit(count)
        assertNotEquals(first, both)
        assertNotEquals(design, first)
        assertEquals(both, parseDefinition(encodeDefinition(both)))
        val renamed = both.edit("Rename status to outcome in Visits")
        assertEquals(design.edit("Rename status to outcome in Visits")
            .edit(sales.replace("status", "outcome")).edit(count.replace("status", "outcome")), renamed)
        assertEquals(first, both.edit("Remove chart Attendance"))
        assertEquals(design, first.edit("Remove chart Net by service"))
    }

    @Test fun aSecondMeasureCanUseTheThirdScreen() {
        val chart = design.edit("Chart Average deposit as average Invoices.amount by owner")
        assertNotEquals(design, chart)
        assertEquals("net", chart.linked?.formula)
        assertEquals("amount", chart.linked?.details?.formula)
        assertEquals(chart, parseDefinition(encodeDefinition(chart)))
    }

    @Test fun invalidGroupingFiltersAndExtraActionsAreRejected() {
        for (invalid in listOf(sales.replace("Visits.net", "Visits.service"), sales.replace("by service where", "by net where"),
            sales.replace("Visits.", "Clients."), sales.replace("where status", "where unknown"),
            sales + " then share", sales + "\nRemove chart Attendance", "Remove chart Attendance",
            "Chart Clients as count Clients by owner", "Chart Fake as sum Visits.fee by month service")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { design.edit(invalid) }
        }
    }
}
