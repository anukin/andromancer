package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPdfRoutingTest {
    private val start = "Build a business app called Cedar. Track customers and visits with a fee. "

    @Test fun askingForAnInvoiceAndReceiptPdfSuppliesTheRightRecords() {
        val tool = BusinessBuilder(start + "Export invoices and receipts as PDFs.")
        val spec = requireNotNull(tool.draft?.design?.linked) { tool.issue ?: "No invoice" }
        assertEquals("Invoices", spec.details?.label)
        assertEquals("amount", spec.details?.formula)
        assertEquals("fee", spec.formula)
        assertTrue(spec.charts.isEmpty())
        assertNull(spec.automation)
    }

    @Test fun receiptsNeedAPaymentLedgerEvenWithoutAnExplicitInvoiceRequest() {
        val tool = BusinessBuilder(start + "Save payment receipts as PDF.")
        assertNull(tool.issue)
        assertEquals("Invoices", tool.draft?.design?.linked?.details?.label)
    }

    @Test fun chartExportsKeepTheRequestedWeekAndPricing() {
        val tool = BusinessBuilder(start + "Show weekly earnings. Export the dashboard as a PDF.")
        val spec = requireNotNull(tool.draft?.design?.linked) { tool.issue ?: "No dashboard" }
        val chart = spec.charts.single()
        assertEquals(ChartGroup.WEEK, chart.group)
        assertEquals("fee", chart.field)
        assertNull(spec.details)
    }
}
