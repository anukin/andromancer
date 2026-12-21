package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class PaymentLedgerTest {
    private val invoice = mapOf("label" to "Trim", "date" to "2024-02-29", "amount" to "63.00")
    private val payment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2024-03-01", "40.00")
    private val refund = payment.copy(kind = PaymentKind.REFUND, amount = "10.50")
    private val start = "Create a business app called Maple. Track clients and visits with a fee. "

    @Test fun exactCentsPartialFullRefundAndRepayment() {
        val full = listOf(payment, payment.copy(amount = "23.00"))
        assertEquals("Paid", ledgerBalance(invoice, full).status)
        val reopen = ledgerBalance(invoice, full + refund)
        assertEquals(LedgerBalance("63.00", "63.00", "10.50", "52.50", "10.50"), reopen)
        assertEquals("Part paid", reopen.status)
        val again = full + refund + payment.copy(amount = "10.49")
        assertEquals("0.01", ledgerBalance(invoice, again).due)
        assertEquals("Paid", ledgerBalance(invoice, again + payment.copy(amount = "0.01")).status)
        assertEquals("Refunded", ledgerBalance(invoice, listOf(payment, refund.copy(amount = "40.00"))).status)
        assertEquals("No charge", ledgerBalance(invoice + ("amount" to "0.00"), emptyList()).status)
    }

    @Test fun invalidPrefixesAndBackdatedEventsCannotBeHiddenByALaterPaymentOrRefund() {
        for (bad in listOf(listOf(refund, payment), listOf(payment, payment, refund.copy(amount = "40.00")),
            listOf(payment, refund.copy(amount = "40.01")), listOf(payment.copy(date = "2024-02-28")),
            listOf(payment, refund.copy(date = "2024-02-29")), listOf(payment.copy(date = "2024-02-30")),
            listOf(payment.copy(amount = "40")), listOf(payment.copy(amount = "0.00")),
            listOf(payment.copy(amount = "1e2")), listOf(refund.copy(amount = "-0.01")))) {
            assertThrows(IllegalArgumentException::class.java) { ledgerBalance(invoice, bad) }
        }
        assertEquals(payment, payment.copy(amount = "40").normalized())
        assertThrows(IllegalArgumentException::class.java) { ledgerBalance(invoice + ("amount" to "63"), emptyList()) }
    }

    @Test fun totalsDoNotNetUnpaidInvoicesAgainstTheWrongOwner() {
        val alex = LinkedRow(1L, mapOf("name" to "Alex"))
        val one = InvoiceLedger(alex, alex.copy(id = 2), LinkedRow(1, invoice), listOf(payment, refund))
        val two = InvoiceLedger(alex.copy(id = 3), alex.copy(id = 4), LinkedRow(2, invoice), emptyList())
        assertNotEquals(one.path, two.path)
        assertEquals(LedgerBalance("126.00", "40.00", "10.50", "29.50", "96.50"),
            listOf(one, two).ledgerTotals())
        assertEquals("63.00", two.balance.due)
        assertEquals("33.50", one.balance.due)
        assertEquals("0.00", emptyList<InvoiceLedger>().ledgerTotals().invoiced)
    }

    @Test fun restrictToAnExplicitInvoiceAmountWithoutAnotherRule() {
        val spec = BusinessBuilder(start + "Keep invoices.").draft!!.design.linked!!
        val detail = spec.details!!
        assertTrue(spec.supportsPayments)
        assertFalse(spec.copy(details = null).supportsPayments)
        assertFalse(spec.copy(details = detail.copy(formula = "cost")).supportsPayments)
        assertFalse(spec.copy(details = detail.copy(label = "Orders")).supportsPayments)
        assertFalse(spec.copy(details = detail.copy(fields = detail.fields.drop(1))).supportsPayments)
        assertFalse(spec.copy(details = detail.copy(fields = detail.fields.map {
            if (it.name == "date") it.copy(type = ArgumentType.TEXT) else it })).supportsPayments)
    }

    @Test fun collectionCredentialsAutomaticActionsAndUnsupportedReportingStayOut() {
        for (request in listOf("Process a payment.", "Track payments and charge the customer.",
            "Take payments.", "Collect partial payments.", "Pay online.", "Record payments by card.",
            "Record payments with account transfer.", "Give refunds.", "Refund each payment.",
            "Log refunds and pay out.", "Keep invoices and automatically record payments.",
            "Show weekly refunds.", "Track payments. Show monthly payment amounts.", "Do not track payments.")) {
            val tool = BusinessBuilder(start + request)
            assertNull(request, tool.draft)
            assertNotNull(request, tool.issue)
        }
    }

    @Test fun repeatedPaymentsAndRefundsCanReachTheBoundButNeverExceedIt() {
        val large = invoice + ("amount" to "999999999.99")
        val all = List(MAX_PAYMENT_EVENTS) {
            PaymentEntry(if (it % 2 == 0) PaymentKind.PAYMENT else PaymentKind.REFUND,
                PaymentMethod.OTHER, "2024-03-01", "999999999.99")
        }
        val result = ledgerBalance(large, all)
        assertEquals("4999999999950.00", result.paid)
        assertEquals("999999999.99", result.due)
        assertThrows(IllegalArgumentException::class.java) { ledgerBalance(large, all + payment) }
    }
}
