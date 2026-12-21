package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class InvoiceBoundaryTest {
    private val base = "Orders|log|customer:text,item:text,qty:whole,price:decimal|product(qty,price)|pdf(customer)"
    private fun order() = mapOf("customer" to "Ada", "item" to "Paper", "qty" to "2.00", "price" to "4.00")
    private fun rejects(task: String, raw: String) {
        assertThrows(IllegalArgumentException::class.java) { compileForm(task, raw) }
    }

    @Test fun supplierIsNeverSubstitutedForTheBillingCustomer() {
        val request = "Make an invoice PDF per customer number with supplier, item, quantity and price."
        for (name in listOf("customer_number", "customer_code", "customername", "client_id")) {
            val fields = "Orders|log|$name:text,supplier:text,item:text,qty:whole,price:decimal"
            rejects(request, "$fields|product(qty,price)|group(supplier) pdf(supplier)")
            rejects(request, "$fields|product(qty,price)|group(supplier) pdf($name)")
            val proposal = compileForm(request, "$fields|-|-")
            assertEquals(name, proposal.design.form!!.pdf)
            val first = (order() - "customer") + mapOf(name to "A", "supplier" to "Store")
            val second = first + (name to "B") + ("item" to "Envelopes")
            val bill = pdfContents(proposal.design, listOf(first, second), "A")
            assertEquals("8.00", bill.total)
            assertTrue("Paper" in bill.lines.single())
            assertFalse("Envelopes" in bill.lines.single())
        }
        rejects(request, base.replace("customer", "supplier"))
        rejects(request, base.replace("item:text", "item:text,customer_id:whole"))
    }

    @Test fun aSavedSupplierKeyCannotMixTwoCustomersDuringExport() {
        val old = parseForm("Orders|log|customer_number:text,supplier:text,item:text,qty:whole,price:decimal|" +
            "product(qty,price)|pdf(supplier)")
        val rows = listOf("A", "B").map { id ->
            (order() - "customer") + mapOf("customer_number" to id, "supplier" to "Store")
        }
        val reopened = parseDefinition(encodeDefinition(old))
        assertEquals(rows, validateData(reopened, AppData(records = rows)).records)
        assertThrows(IllegalArgumentException::class.java) { pdfContents(reopened, rows, "Store") }
        assertEquals("B", rows.last()["customer_number"])
    }

    @Test fun costCannotStandInForAnAmbiguousSellingPrice() {
        val task = "Make a customer invoice PDF with item, quantity, cost and selling price. Calculate from selling price."
        val fields = "Retail|log|customer:text,item:text,qty:whole,cost:decimal,selling_price:decimal"
        rejects(task, "$fields|-|-")
        val wrong = "$fields|product(qty,cost)|pdf(customer)"
        rejects(task, wrong)
        val item = (order() - "price") + mapOf("cost" to "4.00", "selling_price" to "9.00")
        assertThrows(IllegalArgumentException::class.java) {
            pdfContents(parseForm(wrong), listOf(item), "Ada")
        }
    }

    @Test fun multipleCustomersCanBuyTheSameItemWithDistinctLineIdentifiers() {
        val request = "Make an invoice PDF. Different customers can order the same item."
        rejects(request, "$base unique(item)")
        rejects(request, "$base unique(item,qty)")
        val serialFirst = base.replace("item:text", "serial:text,item:text") + " unique(serial)"
        val accepted = compileForm("$request Each serial is unique.", serialFirst)
        assertEquals(listOf("serial"), accepted.design.form!!.unique)
    }

    @Test fun adjustmentIsBlockedForPluralPdfsAndManualDesigns() {
        val bad = "$base adjust(qty)"
        rejects("Make invoice PDFs per customer", bad)
        assertThrows(IllegalArgumentException::class.java) { checkFormRequest("", bad) }
        assertEquals("customer", checkFormRequest("", base).form!!.pdf)
    }

    @Test fun oldInvoiceQuantitiesCannotBeChangedWithReceiveOrSell() {
        val old = parseDefinition(encodeDefinition(parseForm("$base adjust(qty)")))
        val data = validateData(old, AppData(records = listOf(order())))
        val app = SavedApp(1, 1, old, data)
        val target = order().mapKeys { "old." + it.key } + mapOf("position" to "1", "units" to "1")
        for (action in listOf("sell", "receive")) {
            assertThrows(IllegalArgumentException::class.java) { executeAction(app, AppCall(1, 1, action, target)) }
        }
        assertEquals("2.00", app.data.records.single()["qty"])
        assertThrows(IllegalArgumentException::class.java) { pdfContents(old, data.records, "Ada") }
    }
}
