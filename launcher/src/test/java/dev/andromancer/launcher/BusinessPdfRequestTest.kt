package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessPdfRequestTest {
    private val start = "Create a business app called Pine. Track clients and bookings with a fee. "

    @Test fun savingIsManualWithoutCredentialsOrSendingToAnotherApp() {
        for (suffix in listOf("Export invoices as PDFs. Send them.", "Email my receipts as PDFs.",
            "Export data.", "Export invoices to PDF automatically.", "Upload the PDF.",
            "Automatically export invoices as PDFs.", "Export passwords as PDFs.",
            "Export invoices as PDFs. Export my customers.", "I do not want PDFs.",
            "Export payment receipts as PDFs. Pay my clients.")) {
            val tool = BusinessBuilder(start + suffix)
            assertNull(suffix, tool.draft)
            assertNotNull(suffix, tool.issue)
        }
    }

    @Test fun explicitInvoiceAndReportRequestsRemainSeparateFromPermissionAndPricing() {
        val prompt = start + "Export invoices, receipts and reports as PDFs."
        val spec = requireNotNull(BusinessBuilder(prompt).draft?.design?.linked)
        assertTrue(spec.supportsPayments)
        assertEquals("fee", spec.formula)
        assertEquals(listOf("Weekly totals", "Entries by status", "Invoices by owner"), spec.charts.map { it.name })
        assertNull(spec.automation)
        val model = BusinessPlanner(readBusinessBrief(prompt))
        assertFalse(model.prompt.contains("Export invoices"))
        assertTrue(model.prompt.contains("Keep invoices. Dashboard."))
        val edited = model.review("Pine|Clients|Bookings|-|service|-|FEE")
        assertTrue(edited.design.linked!!.supportsPayments)
    }
}
