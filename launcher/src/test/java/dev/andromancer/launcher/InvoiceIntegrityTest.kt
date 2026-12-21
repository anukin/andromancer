package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class InvoiceIntegrityTest {
    private val request = "Make private invoice PDFs per customer with a description, quantity and unit price. Show line totals."
    private val base = "Invoices|log|customer:text,description:text,qty:whole,unit_price:decimal"
    private val good = "$base|product(qty,unit_price)|group(customer) pdf(customer)"
    private val wrongRecipient = "$base|product(qty,unit_price)|pdf(description)"
    private val wrongPrice = "$base,tax:decimal|product(qty,tax)|pdf(customer)"
    private fun row(customer: String, item: String, qty: String, price: String) =
        mapOf("customer" to customer, "description" to item, "qty" to qty, "unit_price" to price)

    @Test fun recipientMustBeTheCustomerEvenWhenTwoBuyersOrderIdenticalWork() {
        assertThrows(IllegalArgumentException::class.java) { compileForm(request, wrongRecipient) }
        assertThrows(IllegalArgumentException::class.java) { checkFormRequest("", wrongRecipient) }
        val form = checkFormRequest(request, good)
        val orders = listOf(row("North", "Repair", "1.00", "10.00"),
            row("north", "Repair", "2.00", "30.00"), row("North", "Cable", "4.00", "2.00"))
        val original = pdfContents(form, orders, "North")
        assertEquals("18.00", original.total)
        assertEquals(2, original.lines.size)
        assertTrue(original.lines[0].contains("Repair") && original.lines[0].contains("10.00"))
        assertTrue(original.lines[1].contains("Cable") && original.lines[1].contains("8.00"))
        assertFalse(original.lines.any { "60.00" in it || "30.00" in it })
        val other = pdfContents(form, orders, "north")
        assertEquals("60.00", other.total)
        assertTrue(other.lines.single().contains("Repair"))
        assertFalse(other.lines.single().contains("Cable"))
        assertEquals(mapOf("North" to listOf("Total value 18.00"), "north" to listOf("Total value 60.00")),
            form.form!!.breakdown(orders))
        val nonInvoice = parseForm("Fees|log|name:text,fee:decimal|sum(fee)|group(name)")
        assertEquals(mapOf("North" to listOf("Total fee 70.00")), nonInvoice.form!!.breakdown(listOf(
            mapOf("name" to "North", "fee" to "10.00"), mapOf("name" to "north", "fee" to "60.00"))))
    }

    @Test fun priceCannotPointToTaxOrToTheQuantityItself() {
        for (bad in listOf(wrongPrice, "$base|product(qty,qty)|pdf(customer)",
            "$base|product(unit_price,unit_price)|pdf(customer)")) {
            assertThrows(bad, IllegalArgumentException::class.java) { checkFormRequest("", bad) }
            assertThrows(bad, IllegalArgumentException::class.java) { compileForm(request, bad) }
        }
        val valid = checkFormRequest(request, good.replace("customer", "client"))
        assertEquals("client", valid.form?.pdf)
    }

    @Test fun editableTotalsCannotImpersonateCalculatedFields() {
        for (field in listOf("line_total","grand_total")) {
            val line = "$base,$field:decimal|product(qty,unit_price)|pdf(customer)"
            assertThrows(IllegalArgumentException::class.java) { checkFormRequest("", line) }
        }
    }

    @Test fun unsafeStoredFormsCanReopenButCannotExportTheWrongRecordsOrPrice() {
        val old = parseDefinition(encodeDefinition(parseForm(wrongRecipient)))
        val orders = listOf(row("North", "Repair", "1.00", "10.00"), row("East", "Repair", "2.00", "30.00"))
        assertEquals(orders, validateData(old, AppData(records = orders)).records)
        assertThrows(IllegalArgumentException::class.java) { pdfContents(old, orders, "Repair") }
        val taxed = parseDefinition(encodeDefinition(parseForm(wrongPrice)))
        val withTax = orders.map { it + ("tax" to "5.00") }
        assertEquals(withTax, validateData(taxed, AppData(records = withTax)).records)
        assertThrows(IllegalArgumentException::class.java) { pdfContents(taxed, withTax, "East") }
        val saved = SavedApp(1, 1, taxed, AppData(records = withTax))
        assertThrows(IllegalArgumentException::class.java) { executeAction(saved, AppCall(1, 1, "summary")) }
        assertEquals(withTax, saved.data.records)
    }
}
