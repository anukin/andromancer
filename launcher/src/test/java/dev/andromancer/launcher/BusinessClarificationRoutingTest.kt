package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessClarificationRoutingTest {
    @Test fun anUnpricedInvoiceWaitsForTheOwnerInsteadOfChoosingAnAmount() {
        val tool = BusinessBuilder("Build a studio app. Track artists and sessions. Include invoices.")
        assertNull("The owner has not confirmed how to price a session", tool.draft)
        assertNull(tool.issue)
        assertNull(tool.generating)
    }

    @Test fun conflictingRatesDoNotReachTheModelOrChooseTheFirstFormula() {
        val request = "Build a studio business app. Track artists and sessions with hours and rate or quantity and price."
        for (model in listOf(null, PhoneModel.QWEN3)) {
            val tool = BusinessBuilder(request, model)
            assertNull("The two formulas need a decision", tool.draft)
            assertNull(tool.generating)
            assertNull(tool.issue)
        }
    }

    @Test fun clearPricingWithExplicitScreensCanStillGoStraightToReview() {
        val tool = BusinessBuilder("Build a studio app. Track artists and sessions with hours and rate.")
        assertEquals("hours * rate", tool.draft?.design?.linked?.formula)
    }
}
