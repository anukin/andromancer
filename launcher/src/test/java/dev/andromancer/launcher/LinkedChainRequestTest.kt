package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedChainRequestTest {
    private val heading = "Make an app called Ledger with customers, appointments and invoices."
    private val sections = "Customers have name. Appointments have service, date and fee. Invoices have label and amount."
    private val base = "$heading $sections"
    private val outer = "Total fee per customer."
    private val inner = "Total amount per appointment."
    private val command = "$base $outer $inner"
    private val visits = LinkedSpec("Customers", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", listOf(RecordField("service", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
            RecordField("fee", ArgumentType.DECIMAL)), "fee")
    private val invoices = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
        RecordField("amount", ArgumentType.DECIMAL)), "amount")
    private val attachment = "Add Invoices under Visits. Invoices have label and amount. Total amount per visit."

    @Test fun createsANestedDesignWithIndependentOptionalTotalsInEitherOrder() {
        val spec = visits.copy(children = "Appointments", details = invoices)
        val expected = linkedDefinition("Ledger", spec)
        assertEquals(expected, linkedChainRequest(command))
        assertEquals(expected, linkedChainRequest("$base $inner $outer"))
        assertEquals(expected, linkedChainRequest(command.replace("appointments and", "appointments, and")))
        assertEquals(spec.copy(formula = null), linkedChainRequest("$base $inner")?.linked)
        assertEquals(spec.copy(details = invoices.copy(formula = null)), linkedChainRequest("$base $outer")?.linked)
        assertEquals(spec.copy(formula = null, details = invoices.copy(formula = null)),
            linkedChainRequest(base.removeSuffix("."))?.linked)
    }

    @Test fun generalExamplesReuseTypedFieldsAndArithmeticAndKeepMultiwordLabels() {
        val input = "Could you please build me a linked app named Lab Log with sites, studies and sample readings. " +
            "Sites have name and site number. Studies have label:text, size:decimal and started:date. " +
            "Sample readings have code:text and value:decimal. Sum size times 0.25 per site. Total value per study."
        val design = requireNotNull(linkedChainRequest(input))
        assertEquals("Lab Log", design.title)
        val spec = requireNotNull(design.linked)
        assertEquals(RecordField("site_number", ArgumentType.TEXT), spec.parentFields.last())
        assertEquals(RecordField("started", ArgumentType.DATE), spec.childFields.last())
        assertEquals("size * 0.25", spec.formula)
        assertEquals("Sample readings", spec.details?.label)
        assertEquals("value", spec.details?.formula)
        assertEquals(design, parseDefinition(encodeDefinition(design)))
    }

    @Test fun leavesOrdinaryCommandsFormsAndPairsToTheirExistingParsers() {
        val pair = "Make an app called Clients with customers and visits. Customers have name. Visits have service and fee."
        for (input in listOf("", "Make a counter", "Open Linked App", "Create an app called Sales with name, date and price.",
            "Make an app called Sales with services, costs and notes fields.", pair,
            "$pair Total fee per customer.", "Make an app called Studio with customers and orders.", attachment)) {
            assertNull(input, linkedChainRequest(input))
        }
        assertNotNull(linkedRequest(pair))
        for (input in listOf("Add field name to Visits", "Add a field amount under Visits", "Rename fee to price",
            "Total fee per customer", command)) assertNull(input, linkedAttachment(visits, input))
    }

    @Test fun rejectsMissingOrAmbiguousScreensInvalidScopesUnsupportedCombinationsAndMalformedFields() {
        for (bad in listOf(
            heading, "$heading Customers have name.", base.replace("Appointments have", "Jobs have"),
            base.replace("appointments and invoices", "appointments, invoices and payments"),
            base.replace("invoices", "customers").replace("Invoices", "Customers"),
            base.replace("label and amount", "amount and label"), base.replace("label and amount", "label:text and amount"),
            base.replace("label and amount", "label and label"), base.replace("and fee", "and fee and send email"),
            "$base Total amount per customer.", "$base Total fee per appointment.", "$base Total amount per invoice.",
            "$base $inner $inner", "$base $outer $outer", "$command Then delete it.", "$base Open settings.",
            "$base Total amount / 0 per appointment.", base.replace("and amount", "and amount and open settings"),
            base.replace("Customers have", "\nCustomers have"), "$base " + "x".repeat(513),
        )) assertThrows(bad, IllegalArgumentException::class.java) { linkedChainRequest(bad) }
    }

    @Test fun attachesOnlyToTheExactSecondScreenAndRequiresAnIndependentValidSchema() {
        assertEquals(LinkedEdit.Attach(invoices), linkedAttachment(visits, attachment))
        assertEquals(LinkedEdit.Attach(invoices.copy(formula = null)),
            linkedAttachment(visits, "Please add invoices under visits. Invoices have label and amount"))
        val other = visits.copy(children = "Work orders")
        val change = linkedAttachment(other, "Add Parts under Work Orders. Parts have name, quantity and unit price. " +
            "Total quantity times unit price per work order.")
        assertEquals("quantity * unit_price", change?.details?.formula)
        for (bad in listOf(
            "Add Invoices under Visits.", attachment.replace("under Visits", "under Customers"),
            attachment.replace("under Visits", "under Visit"), attachment.replace("Invoices have", "Receipts have"),
            attachment.replace("per visit", "per customer"), attachment.replace("Total amount", "Total fee"),
            attachment.replace("Invoices", "Customers"), attachment.replace("Invoices", "Visits"),
            attachment.replace("label and amount", "label:text and amount"), "$attachment Then email it.",
            "$attachment Total amount per visit.", "Add Invoices under Visits. Invoices have name and open maps.",
        )) assertThrows(bad, IllegalArgumentException::class.java) { linkedAttachment(visits, bad) }
        assertThrows(IllegalArgumentException::class.java) { linkedAttachment(visits.copy(details = invoices), attachment) }
    }
}
