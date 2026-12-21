package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class EntryRequestTest {
    private val invoice = "Invoice Reed for 3 prints at 12.50 on 2026-02-14"
    private val correction = "Change entry 42 in Dated invoices: "
    private val payment = "Mark Reed’s last invoice as paid"

    private fun reject(text: String): String {
        val failure = assertThrows(text, IllegalArgumentException::class.java) { parseEntryRequest(text) }
        return requireNotNull(failure.message).also { assertTrue(it.startsWith("Try “")) }
    }

    @Test fun paymentKeepsCustomerSpellingAndRequiresOneExplicitState() {
        assertEquals(EntryRequest.Payment("Reed", "paid", null), parseEntryRequest(payment))
        assertEquals(EntryRequest.Payment("Reed", "unpaid", "Dated invoices"),
            parseEntryRequest("Mark Reed's latest invoice as unpaid in Dated invoices"))
        assertEquals(EntryRequest.Payment("O’Connor Studio", "paid", "Sam's Bills"),
            parseEntryRequest("Please, MARK O’Connor Studio's LAST INVOICE AS PAID in Sam's Bills."))
        for (text in listOf(
            "Mark Reed's invoice as paid", "Mark Reed's first invoice as paid", "Mark Reed's last invoice",
            "Mark Reed's latest invoice as pending", "Mark Reed's latest invoice as not paid",
            "Mark no one's latest invoice as paid", "Mark all invoices as paid", "Mark her last invoice as paid",
            "Mark Reed and Maple's last invoice as paid", "Mark Reed's last invoice as unpaid or paid",
            "$payment in Books in Shop", "$payment in Books then remove it", "$payment in Books and delete it",
            "$payment, except today", "$payment in #2", "$payment in"
        )) reject(text)
    }

    @Test fun invoiceRequiresOneCustomerJobQuantityUnitPriceAndRealDate() {
        val expected = EntryRequest.Invoice("Reed", "prints", "3", "12.50", "2026-02-14", null)
        assertEquals(expected, parseEntryRequest(invoice))
        assertEquals(expected.copy(target = "Dated invoices"), parseEntryRequest("$invoice in Dated invoices."))
        assertEquals(EntryRequest.Invoice("Étoile Design", "on-site hours", "2.5", "9", "2024-02-29", "Shop"),
            parseEntryRequest("Please invoice Étoile Design for 2.5 on-site hours at 9 on 2024-02-29 in Shop"))
        for (text in listOf(
            "Invoice Reed for prints at 12.50 on 2026-02-14", "Invoice Reed for 3 at 12.50 on 2026-02-14",
            "Invoice Reed for 3 prints on 2026-02-14", "Invoice Reed for 3 prints at 12.50",
            invoice.replace("Reed", "Reed or North"), invoice.replace("Reed", "everyone"),
            invoice.replace("3 prints", "3 prints for 2 buyers"), "$invoice in Books in Shop",
            "$invoice and sell 3 prints", "$invoice in Books then mark it paid", "$invoice in Books; email me",
            invoice.replace("2026-02-14", "2026-02-29"), invoice.replace("2026-02-14", "today")
        )) reject(text)
        for (value in listOf("0", "0.00", "-1", "+1", "01", "2.001", "1000000000")) {
            reject(invoice.replace("3 prints", "$value prints"))
        }
        for (value in listOf("-1", "1e4", "NaN", "1,200", "10.001", "1000000000")) {
            reject(invoice.replace("12.50", value))
        }
    }

    @Test fun correctionsPreserveValuesAndNeverChooseAnotherEntryOrApp() {
        assertEquals(EntryRequest.Correction(42, "Dated invoices", mapOf("price" to "15", "job" to "Design")),
            parseEntryRequest(correction + "price=15,job=Design"))
        assertEquals(EntryRequest.Correction(10_000, "Project Notes",
            mapOf("day" to "2024-02-29", "body" to "Meet Léa at 9:30!")),
            parseEntryRequest("Edit entry 10000 in Project Notes: Day = 2024-02-29, BODY = Meet Léa at 9:30!"))
        for (verb in listOf("Correct", "Update", "Change")) {
            assertEquals(EntryRequest.Correction(1, "Stock", mapOf("sku" to "A-12")),
                parseEntryRequest("$verb entry 1 in Stock: sku=A-12"))
        }
        for (position in listOf("0", "01", "+1", "-2", "10001", "9999999999999999", "last")) {
            reject("Change entry $position in Stock: sku=A-12")
        }
        for (fields in listOf(
            "price=20,PRICE=1", "job=", "=Value", "job==fold", "job=fold,", "price=1,,job=Two",
            "position=1", "old.price=1", "one=1,two=2,three=3,four=4,five=5,six=6,seven=7",
            "job=Design and send it", "job=Design. Remove it", "job=Fold; mark paid",
            "price=10\njob=Stock", "job=AB\u202eCD", "job=" + "Z".repeat(MAX_ITEM_LENGTH + 1)
        )) reject(correction + fields)
        reject("Change entry 42: job=Design")
        reject("Change entry 42 in Stock in Sales: job=Design")
        reject("Change entry 42 in Stock: ")
    }

    @Test fun errorsUseFixedExamplesWithoutEchoingTheRequest() {
        for ((a, b) in listOf(
            "Mark PrivateOne's invoice as paid" to "Mark PrivateTwo's invoice as paid",
            "Invoice PrivateOne for 4" to "Invoice PrivateTwo for 4",
            correction + "PrivateOne=" to correction + "PrivateTwo="
        )) {
            val message = reject(a)
            assertEquals(message, reject(b))
            assertFalse(message.contains("Private"))
        }
    }

    @Test fun unrelatedCommandsQuestionsAndWorkflowsFallThrough() {
        for (text in listOf(
            "", "Add to Stock: item=Box,units=1,price=2", "Add tea for 4", "Make an invoice app",
            "Invoice status", "Dated invoices", "Show unpaid invoices", "Which invoices remain unpaid?",
            "Invoice totals for last month", "Invoice information for Reed?",
            "Did you mark Reed’s last invoice as paid?", "Don’t mark Reed’s last invoice as paid",
            "Mark period start", "Add a payment status to each invoice", "Open Dated invoices",
            "Every Monday show summary of Dated invoices", "When an invoice is paid update Stock",
            "Create a workflow to invoice Reed for 3 prints and update Stock"
        )) assertNull(text, parseEntryRequest(text))
    }
}
