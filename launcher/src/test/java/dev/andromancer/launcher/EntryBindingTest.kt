package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class EntryBindingTest {
    private val add = requireNotNull(parseEntryRequest("Invoice Reed for 3 Prints at 12.50 on 2026-02-14"))
    private val mark = requireNotNull(parseEntryRequest("Mark Reed's latest invoice as paid"))

    private fun design(day: String) =
        SavedDesign(1, 1, parseForm(PAYMENT_INVOICE.replace("date:date", "$day:date")))

    @Test fun creationCannotStoreTheIssueDateAsADueDate() {
        assertTrue(add.supports(design("issued_on")))
        assertFalse("A due date is not an issue date", add.supports(design("due_date")))
    }

    @Test fun aPaymentCannotChooseTheLatestInvoiceByDeliveryOrDueDate() {
        assertTrue(mark.supports(design("invoice_date")))
        for (name in listOf("delivery_day", "due_date", "paid_on")) {
            assertFalse("Unexpected invoice date binding to $name", mark.supports(design(name)))
        }
    }

    @Test fun addingAnInvoiceMustNotChangeABudgetOutsideTheReview() {
        val budget = parseForm(DATED_INVOICE.replace("|positive(", " remaining(price,quantity)|positive("))
        assertTrue(add.supports(SavedDesign(1, 1, parseForm(DATED_INVOICE))))
        assertFalse("Invoice also changes the saved budget", add.supports(SavedDesign(1, 1, budget)))
    }

    @Test fun aUniqueSupplierCannotStandInForAProductInAnActionPreview() {
        val definition = parseForm("Stock|log|item:text,supplier:text,units:whole|sum(units)|adjust(units) unique(supplier)")
        val app = SavedApp(2, 1, definition, AppData(records = listOf(
            mapOf("item" to "Posters", "supplier" to "Prints", "units" to "10.00"))))
        val request = requireNotNull(parseCommand("Sell 3 of Prints from Stock"))
        assertThrows(IllegalArgumentException::class.java) { request.calls(app) }
    }
}
