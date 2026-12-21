package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

/** Neither plural field names nor the word “under” inside a field value declares a new screen. */
class LinkedChainRoutingTest {
    private val design = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", listOf(RecordField("service", ArgumentType.TEXT)))

    @Test fun explicitFieldsAcceptTheSameSalonHeadingAsSuggestions() {
        val input = "Make a salon app with clients, visits and invoices. " +
            "Clients have name and phone. Visits have service, date and charge. Invoices have label and amount. " +
            "Total charge per client. Total amount per visit."
        for (start in listOf("Make a salon app", "Create an app called Salon", "Make an app")) {
            val app = requireNotNull(linkedChainRequest(input.replace("Make a salon app", start)))
            val spec = requireNotNull(app.linked)
            assertEquals("charge", spec.formula)
            assertEquals(ArgumentType.DECIMAL, spec.childFields.last().type)
            assertEquals("amount", spec.details?.formula)
        }
        assertNull(linkedChainRequest(input.replace("Make a salon app", "Open a salon app")))
        assertThrows(IllegalArgumentException::class.java) {
            linkedChainRequest(input.replace("salon", "salon and send email"))
        }
    }

    @Test fun perClassAndPerChildTotalsAcceptSingularScopeNames() {
        val input = "Make an app called Study with classes, children and lessons. " +
            "Classes have name. Children have name and hours. Lessons have topic and cost. " +
            "Total hours per class. Total cost per child."
        val spec = requireNotNull(linkedChainRequest(input)?.linked)
        assertEquals("hours", spec.formula)
        assertEquals("cost", spec.details?.formula)
    }

    @Test fun fieldDefaultsNeverRequestAnAttachment() {
        for (literal in listOf("Under review", "Filed under A", "\"Table under repair.\"")) {
            for (start in listOf("Add text field", "Add a text field", "Add an extra field")) {
                val request = "$start status to Visits with default $literal"
                assertNull(request, linkedAttachment(design, request))
            }
        }
    }

    @Test fun listsOfOrdinaryFieldsStayInTheFormBuilder() {
        for (description in listOf("hours, rate and notes", "date, hours and miles", "name, fees and tips",
            "hours, fees and notes", "materials, costs and notes fields")) {
            val request = "Make an app called Timesheet with $description."
            assertNull(request, linkedChainRequest(request))
        }
    }
}
