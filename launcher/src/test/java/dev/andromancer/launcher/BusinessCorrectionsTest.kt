package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessCorrectionsTest {
    private val request = "Create an app called Copy. Track clients and visits with a fee."
    private val planner = BusinessPlanner(readBusinessBrief(request))

    @Test fun eachRepairIsExplainedAndPreservesExplicitFields() {
        val draft = planner.review("Other|Clients|Visits|level|status|status|PRICE")
        assertEquals("Copy", draft.design.title)
        assertEquals(listOf("description", "date", "status", "fee"), draft.design.linked!!.childFields.map { it.name })
        assertEquals(2, draft.corrections.size)
        assertTrue(draft.corrections.all { "status" in it })
        assertTrue(planner.review("Other|Owners|Jobs|level|task|type|PRICE").corrections.isEmpty())
    }

    @Test fun maliciousSensitiveOrAmbiguousLabelsAreNeverCleanedIntoADraft() {
        val chart = BusinessPlanner(readBusinessBrief("$request Show earnings by service."))
        for (bad in listOf("email", "account_number", "dob", "mobile", "phone", "address", "send_invoice", "payment",
            "password", "delete_all", "rate", "tax", "pin")) {
            assertThrows(IllegalArgumentException::class.java) { chart.review("Copy|Clients|Visits|level|$bad|notes|FEE") }
            assertThrows(IllegalArgumentException::class.java) { chart.review("Copy|Clients|Visits|-|service|$bad|FEE") }
        }
        val blank = BusinessPlanner(readBusinessBrief("Build a business app for a shop."))
        assertThrows(IllegalArgumentException::class.java) { blank.review("Copy|Jobs|Jobs|level|note|note|PRICE") }
        assertThrows(IllegalArgumentException::class.java) { planner.review("Invalid output") }
    }

    @Test fun capacityAndRequestedDimensionWinOverAnOptionalSuggestion() {
        val terms = "Create a business app. Track customers and sales with quantity and price. " +
            "Give 10% off every third sale. Show earnings by product."
        val plan = BusinessPlanner(readBusinessBrief(terms))
        val raw = plan.review("Hall|Owners|Sales|region|category|product|AMOUNT")
        assertTrue(raw.corrections.isNotEmpty())
        val design = raw.design.linked!!
        assertEquals("product", design.charts.single().groupField)
        assertEquals(listOf("product", "date", "status", "quantity", "price", "net"), design.childFields.map { it.name })
        assertEquals("quantity * price", design.rule?.source)
    }
}
