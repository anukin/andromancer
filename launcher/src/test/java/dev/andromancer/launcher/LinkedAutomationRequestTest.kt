package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

/** Exercise the same public editing boundary on the previous milestone and on this build. */
class LinkedAutomationRequestTest {
    private val base = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val invoice = "When Visits.status becomes completed create Invoices with label from service and amount from net"
    private fun Definition.command(text: String): Definition =
        editedLinkedDesign(linkedEditRequest(requireNotNull(linked), text))

    @Test fun describeOneActionRemoveItAndKeepTheOriginalDesignIntact() {
        val saved = base.command(invoice)
        assertNotEquals(base, saved)
        assertEquals("net", saved.linked?.formula)
        assertEquals("amount", saved.linked?.details?.formula)
        assertEquals(saved, parseDefinition(encodeDefinition(saved)))
        assertEquals(base, saved.command("Remove automation"))
        checkLinkedProgression(base, saved)
        checkLinkedProgression(saved, base)
    }

    @Test fun renamingTheConditionAndBothEndsOfAMappingKeepsTheSameMeaning() {
        fun Definition.rename() = command("Rename status to stage in Visits")
            .command("Rename net to charge in Visits")
            .command("Rename amount to totaldue in Invoices")
        val next = base.command(invoice).rename()
        val request = "When Visits.stage becomes completed create Invoices with label from service and totaldue from charge"
        assertEquals(base.rename().command(request), next)
        assertEquals(base.rename(), next.command("Remove automation"))
    }

    @Test fun rejectWrongScreenMissingDuplicateOrMismatchedFieldsAndAdditionalActions() {
        for (command in listOf(invoice.replace("Visits.", "Clients."), invoice.replace("Invoices", "Visits"),
            invoice.replace("status", "unknown"), invoice.replace("from net", "from service"),
            invoice.replace("label from service", "amount from fee"), invoice.substringBefore(" and "),
            invoice + " and amount from fee", invoice + " then send it", invoice + "\nRemove automation",
            invoice.replace("becomes completed", "becomes completed or booked"), "Remove automation")) {
            assertThrows(command, IllegalArgumentException::class.java) { base.command(command) }
        }
    }
}
