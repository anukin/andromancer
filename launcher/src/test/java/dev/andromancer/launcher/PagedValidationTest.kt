package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class PagedValidationTest {
    @Test fun allStoredInvoiceLinesCanBeValidatedBeyondTheSmallPreviewLimit() {
        val form = requireNotNull(parseForm(DATED_INVOICE).form)
        val line = mapOf("customer" to "Example", "job" to "Cut", "date" to "2028-02-29",
            "quantity" to "1.00", "price" to "4.25")
        val rows = List(MAX_ITEMS + 1) { line }
        validateFormRows(form, rows)
        assertThrows(IllegalArgumentException::class.java) { metricValue(form.metrics.first(), rows) }
    }

    @Test fun globalUniquenessAndNumericTermsStillIncludeLaterPages() {
        val unique = requireNotNull(parseForm("Labels|log|name:text|count()|unique(name)").form)
        val rows = List(MAX_ITEMS) { mapOf("name" to "Item $it") }
        val duplicate = assertThrows(IllegalArgumentException::class.java) {
            validateFormRows(unique, rows + mapOf("name" to "item 0"))
        }
        assertEquals("That entry already exists.", duplicate.message)
        val loan = requireNotNull(parseForm("Loan|log|principal:decimal,rate:decimal,months:whole|payment(principal,rate,months) interest(principal,rate,months)|-").form)
        val valid = mapOf("principal" to "200.00", "rate" to "1.00", "months" to "12.00")
        val rejected = assertThrows(IllegalArgumentException::class.java) {
            validateFormRows(loan, List(MAX_ITEMS) { valid } + (valid + ("months" to "0.00")))
        }
        assertEquals("Enter a whole term of 1 to 1200 months.", rejected.message)
    }
}
