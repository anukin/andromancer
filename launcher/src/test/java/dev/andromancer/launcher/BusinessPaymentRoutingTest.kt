package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPaymentRoutingTest {
    private val start = "Build a business app called Maple. Track customers and orders with a fee. "

    @Test fun localRecordsKeepTheInvoiceAndOrderDistinct() {
        val tool = BusinessBuilder(start + "Keep invoices. Track payments, partial payments, refunds and balances.")
        val design = requireNotNull(tool.draft?.design) { tool.issue ?: "Unexpected clarification" }
        val spec = requireNotNull(design.linked)
        assertEquals("Customers", spec.parents)
        assertEquals("Orders", spec.children)
        assertEquals("fee", spec.formula)
        assertEquals("Invoices", spec.details?.label)
        assertEquals("amount", spec.details?.formula)
        assertNull(spec.automation)
        assertTrue(spec.charts.isEmpty())
    }

    @Test fun partialPaymentTrackingRequiresAnInvoiceEvenWithoutAnExplicitInvoiceRequest() {
        val tool = BusinessBuilder(start + "Record partial payments and refunds.")
        assertNull(tool.issue)
        assertEquals("Invoices", tool.draft?.design?.linked?.details?.label)
    }

    @Test fun aLedgerAndAnEarningsChartCanCoexist() {
        val tool = BusinessBuilder(start + "Keep invoices and track payments. Show weekly earnings.")
        assertNull(tool.issue)
        val spec = requireNotNull(tool.draft?.design?.linked)
        assertEquals("fee", spec.charts.single().field)
        assertEquals("Invoices", spec.details?.label)
    }
}
