package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FormConstraintTest {
    private fun reject(request: String, raw: String) {
        assertThrows(raw, IllegalArgumentException::class.java) { compileForm(request, raw) }
    }

    @Test fun anIncompletePdfCanBeCorrectedWithoutCrashingTheProbe() {
        val request = "An invoice for customers with items, quantity and price."
        val incomplete = "Jobs|log|customer:text,qty:whole,price:decimal|product(qty,price)|pdf(customer)"
        val complete = incomplete.replace("qty:whole", "item:text,qty:whole")
        val attempts = listOf(incomplete, complete).iterator()
        val fixed = runBlocking { proposeCheckedForm(request) { attempts.next() } }
        assertEquals(complete, formLine(fixed.design))
        assertFalse(attempts.hasNext())
    }

    @Test fun explicitWholeQuantitiesAndDecimalPricesMustBeRepresentable() {
        val request = "Build a PDF invoice for customer, item, whole quantity and decimal unit price."
        val good = "Orders|log|customer:text,item:text,qty:whole,price:decimal|product(qty,price)|pdf(customer)"
        reject(request, good.replace("qty:whole", "qty:decimal"))
        reject(request, good.replace("price:decimal", "price:whole"))
        val hours = good.replace("qty:whole", "hours:decimal").replace("qty,", "hours,")
        assertNotNull(compileForm("A customer invoice with fractional hours and unit price in a PDF.", hours))
    }

    @Test fun anUnrelatedTrackerCannotStandInForRequestedTotals() {
        val request = "Record payments. Show the total amount by client and reject zero amounts."
        reject(request, "Clock|timer|25,5")
        reject(request, "Ledger|log|region:text,amount:decimal|sum(amount)|group(region) positive(amount)")
        reject(request, "Ledger|log|amount:decimal|sum(amount)|positive(amount)")
        val good = "Ledger|log|client_name:text,amount:decimal|sum(amount)|group(client_name) positive(amount)"
        assertEquals(good, formLine(compileForm(request, good).design))
    }

    @Test fun aUniqueStockCodeCannotBeReplacedWithAnUnrelatedConstraint() {
        val request = "Track inventory by unique code. Receive and sell stock, and show total value."
        val raw = "Parts|log|code:text,name:text,units:whole,cost:decimal|product(units,cost)|adjust(units)"
        reject(request, "$raw unique(name)")
        reject(request, "$raw unique(code,units)")
        assertEquals(listOf("code"), compileForm(request, "$raw unique(code)").design.form!!.unique)
    }

    @Test fun descriptionsOfInputsAreDifferentFromSendingMessages() {
        val raw = "Contacts|log|name:text,contact:text|count()|-"
        val request = "Record a text customer name and email address. Keep an SMS log."
        assertEquals(raw, formLine(compileForm(request, raw).design))
        for (action in listOf("Email the customer their receipt", "Automatically send receipts to clients",
            "Send an SMS to the customer", "Text each buyer their order number")) {
            reject(action, raw)
        }
    }

    @Test fun abbreviatedAndReversedDurationsRetainTheRequestedRoles() {
        fun timer(request: String) = formLine(compileForm(request, "Interval|timer|12,10").design)
        assertEquals("Interval|timer|135,45", timer("Timer with 2m15s work followed by 45s rest."))
        assertEquals("Interval|timer|135,45", timer("Timer with a 45s break after 2m 15s of work."))
        assertEquals("Interval|timer|60,30", timer("Timer for 1 minute and 30 seconds, work then rest."))
        reject("Timer with 2m75.5s work and 15s rest", "Interval|timer|10,5")
    }
}
