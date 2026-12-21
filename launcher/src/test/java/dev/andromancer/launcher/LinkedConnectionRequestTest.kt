package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

/** Exercise the same edit entry point and archive codec as Personal 0.34. */
class LinkedConnectionRequestTest {
    private val design = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val link = "Link Visits to Clients as Referred by"
    private val total = "Calculate Uninvoiced as Visits.net minus Invoices.amount"

    private fun Definition.edit(text: String): Definition =
        editedLinkedDesign(linkedEditRequest(requireNotNull(linked), text))

    @Test fun namedSecondLinkCanBeReviewedSavedAndRemovedIndependentlyOfOwnership() {
        val linked = design.edit(link)
        assertNotEquals(design, linked)
        assertEquals(linked, parseDefinition(encodeDefinition(linked)))
        assertEquals(design, linked.edit("Remove link for Visits"))
    }

    @Test fun totalAcrossVisitsAndInvoicesSurvivesFieldRenameWithoutReplacingOtherTotals() {
        val rollup = design.edit(total)
        assertNotEquals(design, rollup)
        assertEquals("net", rollup.linked?.formula)
        assertEquals("amount", rollup.linked?.details?.formula)
        val renamed = rollup.edit("Rename net to payable in Visits")
        val rebuilt = design.edit("Rename net to payable in Visits").edit(total.replace(".net", ".payable"))
        assertEquals(rebuilt, parseDefinition(encodeDefinition(renamed)))
        assertEquals(design, rollup.edit("Remove cross-screen total"))
    }

    @Test fun noAmbiguousReferencesNonnumericFieldsOrExtraActions() {
        for (invalid in listOf("Link Visits to Visits as Trigger", "Link Visits to Customers as Owner",
            "Link Invoices to Clients as Referrer", "Link Visits to Clients as Referred by and send SMS",
            "Remove link for Visits", "Remove cross-screen total", total.replace("net", "service"),
            total.replace("Invoices.amount", "Visits.fee"), total.replace("Invoices", "Other"),
            total + " and delete all", total + "\n" + link)) {
            assertThrows(invalid, IllegalArgumentException::class.java) { design.edit(invalid) }
        }
    }
}
