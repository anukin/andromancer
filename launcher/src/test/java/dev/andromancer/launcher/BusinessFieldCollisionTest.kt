package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessFieldCollisionTest {
    private val grocery = BusinessPlanner(readBusinessBrief("Build a grocery app called Millet. " +
        "Track shoppers and sales with quantity and price. Keep invoices. Record payments. " +
        "Show weekly sales and amounts by product. Export invoices as PDFs."))

    @Test fun theInvoiceScreenAlreadyOwnsBillingInThisGroceryDraft() {
        val result = grocery.review("Millet|Shoppers|Sales|type|product|invoice|AMOUNT")
        val spec = result.design.linked!!
        assertEquals("Invoices", spec.details!!.label)
        assertEquals("quantity * price", spec.formula)
        assertEquals(listOf("product", "date", "status", "quantity", "price"), spec.childFields.map { it.name })
        assertTrue(result.corrections.single().contains("invoice", ignoreCase = true))
    }

    @Test fun thePrimaryLabelCannotDuplicateTheInvoiceScreenEither() {
        val plan = BusinessPlanner(readBusinessBrief("Build a business app. Track clients and visits with a fee. Keep invoices."))
        for (field in listOf("invoice", "invoices")) {
            val result = plan.review("Fern|Clients|Visits|-|$field|service|FEE")
            val spec = result.design.linked!!
            assertTrue(spec.supportsPayments)
            assertFalse(field in spec.childFields.map { it.name })
            assertTrue("service" in spec.childFields.map { it.name })
            assertTrue(result.corrections.any { it.contains("invoice", ignoreCase = true) })
        }
    }

    @Test fun preserveTheOnlyUsefulLabelWhenThePriceAlreadyOccupiesTheProposedField() {
        val plan = BusinessPlanner(readBusinessBrief("Build a home bakery app called Clover. " +
            "Track buyers and orders with quantity and price. Give 5 percent off every second completed order. " +
            "Create invoices automatically. Record payments and refunds. Show weekly earnings. " +
            "Add a list called Batches under Orders with code and date."))
        val draft = plan.review("Clover|Buyers|Orders|type|quantity|product|PRICE")
        val spec = draft.design.linked!!
        assertEquals(listOf("product", "date", "status", "quantity", "price", "net"), spec.childFields.map { it.name })
        assertEquals("quantity * price", spec.rule!!.source)
        assertEquals("Batches", spec.related.single().label)
        assertTrue(draft.corrections.any { "product" in it && "quantity" in it })
    }
}
