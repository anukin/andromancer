package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessRuleRoutingTest {
    private val request = "Build a salon management app. Track customers and appointments with a fee. " +
        "Give regular customers a 10% discount every fifth visit. Generate invoices automatically."

    @Test fun theWholeRequestProducesOneDiscountedDesignBeforeAnySave() {
        val tool = linkedTool(request) as BusinessBuilder
        val design = requireNotNull(tool.draft) { tool.issue ?: "No review for the business request" }.design
        val spec = requireNotNull(design.linked)
        assertEquals(5, spec.rule?.every)
        assertEquals("10.00", spec.rule?.amount)
        assertEquals("net", spec.formula)
        assertEquals("completed", spec.automation?.condition?.operand)
        assertEquals("net", spec.automation?.mappings?.single { it.target == "amount" }?.source)
    }

    @Test fun simpleInvoiceListDoesNotGrantOrProposeAnAutomation() {
        val tool = linkedTool("Make a business app. Track clients and visits with a fee. Include invoices.") as BusinessBuilder
        assertNotNull(tool.draft?.design?.linked?.details)
        assertNull(tool.draft?.design?.linked?.automation)
    }

    @Test fun aRequestedAutomationMapsTheFullLineAndNotJustItsUnitPrice() {
        val request = "Create a business app. Track customers and sales with quantity and price. " +
            "Create an invoice when a sale is completed."
        val spec = requireNotNull((linkedTool(request) as BusinessBuilder).draft?.design?.linked)
        assertNotNull("The explicit invoice event was ignored", spec.automation)
        assertEquals("quantity * price", spec.formula)
        assertNotEquals("price", spec.automation!!.mappings.single { it.target == "amount" }.source)
    }
}
