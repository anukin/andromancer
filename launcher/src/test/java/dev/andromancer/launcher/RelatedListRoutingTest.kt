package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class RelatedListRoutingTest {
    private val prompt = "Create a business app called Birch. Track customers and jobs with a fee. Keep invoices."
    private val parts = "Add a list called Parts under Jobs with item, quantity and price. Total quantity times price per job."

    @Test fun addingAFourthListDoesNotReplaceTheThirdScreen() {
        val base = BusinessBuilder(prompt).draft!!.design
        val updated = base.editedLinkedDesign(linkedEditRequest(base.linked!!, parts))
        assertEquals(base.linked?.details, updated.linked?.details)
        val raw = encodeDefinition(updated)
        assertTrue(raw.contains("\"related\""))
        assertTrue(raw.contains("Parts"))
        assertEquals(updated, parseDefinition(raw))
        checkLinkedProgression(base, updated)
    }

    @Test fun twoAdditionalBranchesAndANestedListCanBeDescribedInOneRequest() {
        val source = "$prompt $parts Add a list called Batches under Parts with lot and date. " +
            "Add a list called Vehicles under Customers with name and code."
        val tool = BusinessBuilder(source)
        val design = requireNotNull(tool.draft?.design) { tool.issue ?: "A parts list should not change job pricing." }
        assertEquals("fee", design.linked?.formula)
        val raw = encodeDefinition(design)
        assertTrue(raw.contains("\"related\""))
        assertTrue(raw.contains("Batches"))
        assertTrue(raw.contains("Vehicles"))
        assertTrue(raw.contains("quantity * price"))
        assertEquals(design, parseDefinition(raw))
    }

    @Test fun aMissingOwnerCannotSilentlyDropARequestedList() {
        val tool = BusinessBuilder("$prompt Add a list called Checks under Visits with task and date.")
        assertNotNull(tool.issue)
        assertNull(tool.draft)
    }
}
