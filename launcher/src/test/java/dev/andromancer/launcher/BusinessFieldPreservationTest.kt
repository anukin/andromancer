package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessFieldPreservationTest {
    @Test fun preserveReferenceNumbersAndUnrelatedLabels() {
        val words = "Build a business app called Pine. Track clients and jobs with a fee."
        val withInvoices = BusinessPlanner(readBusinessBrief("$words Keep invoices."))
        val without = BusinessPlanner(readBusinessBrief(words))
        val reference = withInvoices.review("Pine|Clients|Jobs|region|task|invoice_number|FEE")
        val plain = without.review("Pine|Clients|Jobs|type|task|invoice|FEE")
        assertTrue("invoice_number" in reference.design.linked!!.childFields.map { it.name })
        assertTrue("invoice" in plain.design.linked!!.childFields.map { it.name })
        assertTrue(plain.corrections.isEmpty() && reference.corrections.isEmpty())
    }

    @Test fun anUnsafeFieldCannotBePromotedEvenWhenCapacityIsExhausted() {
        val plan = BusinessPlanner(readBusinessBrief("Build a business app. Track clients and jobs with quantity and price. " +
            "Give 5 percent off every second completed job. Keep invoices."))
        for (bad in listOf("pin", "phone", "send_invoice", "payment", "tax")) {
            assertThrows(IllegalArgumentException::class.java) { plan.review("Pine|Clients|Jobs|-|invoice|$bad|PRICE") }
        }
        val full = plan.review("Pine|Clients|Jobs|-|quantity|invoices|PRICE")
        assertEquals(listOf("description", "date", "status", "quantity", "price", "net"),
            full.design.linked!!.childFields.map { it.name })
        assertEquals(2, full.corrections.size)
    }
}
