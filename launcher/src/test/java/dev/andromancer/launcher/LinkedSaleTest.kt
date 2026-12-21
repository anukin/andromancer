package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedSaleTest {
    private val invoice = "Invoice Reed for 3 Prints at 12.50 on 2026-02-14"
    private val sale = "$invoice and deduct from Stock"
    private val stock = parseForm("Stock|log|item:text,units:whole|sum(units)|adjust(units) unique(item)")
    private val bill = parseForm(DATED_INVOICE)

    @Test fun aLinkedRequestNamesExactlyOneStockAppAndOnlyEligiblePairsAreShown() {
        val request = requireNotNull(parseEntryOrder(sale))
        assertEquals("Stock", request.stockTitle)
        assertEquals(parseEntryRequest(invoice), request.request)
        val apps = listOf(SavedDesign(1, 2, bill), SavedDesign(2, 1, stock),
            SavedDesign(3, 1, stock.copy(title = "Warehouse")), SavedDesign(4, 3, stock),
            SavedDesign(5, 1, parseForm("Stock|log|item:text,units:whole|sum(units)|-")))
        assertEquals(listOf(2L, 4L), request.plans(apps).map { it.stock!!.id })
        assertEquals(1, requireNotNull(parseEntryOrder(invoice)).plans(apps).size)
        assertNull(requireNotNull(parseEntryOrder(invoice)).plans(apps).single().stock)
        assertEquals(request, parseEntryOrder("$invoice and deduct them from Stock."))
        assertNull(parseEntryOrder("Sell 2 of Box from Stock"))
    }

    @Test fun incompleteChainedAndFractionalSalesCannotBecomeIndependentInvoices() {
        for (bad in listOf("$sale and send it", "$sale and deduct from Items", "$invoice and deduct from",
            sale.replace("3 Prints", "1.1 Prints"), "$sale or Items", "$sale if paid", "$sale; delete",
            "$sale and reset", "Mark Reed's last invoice as paid and deduct from Stock")) {
            assertThrows(IllegalArgumentException::class.java) { parseEntryOrder(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            requireNotNull(parseEntryOrder(sale)).plans(listOf(SavedDesign(1, 1, bill)))
        }
    }
}
