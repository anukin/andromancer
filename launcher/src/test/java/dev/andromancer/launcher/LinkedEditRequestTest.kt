package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedEditRequestTest {
    private val name = RecordField("name", ArgumentType.TEXT)
    private val service = RecordField("service", ArgumentType.TEXT)
    private val amount = RecordField("amount", ArgumentType.DECIMAL)
    private val hours = RecordField("hours", ArgumentType.DECIMAL)
    private val rate = RecordField("rate", ArgumentType.DECIMAL)
    private val spec = LinkedSpec("Customers", listOf(name, amount), "Visits", listOf(service, amount, rate), "amount")

    @Test fun parsesTypedAddsAndPreservesTheDefaultForReview() {
        assertEquals(LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("phone", ArgumentType.TEXT), "Unknown"),
            linkedEditRequest(spec, "Add a text field called phone to Customers with default Unknown"))
        assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN, hours, "0"),
            linkedEditRequest(spec, "Add decimal field hours to Visits with default 0"))
        assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("visit_date", ArgumentType.DATE), "2024-02-29"),
            linkedEditRequest(spec, "Add a date field called visit date to Visits with default 2024-02-29"))
        assertEquals(LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("display_label", ArgumentType.TEXT), "Fish and Chips, Inc."),
            linkedEditRequest(spec, "  ADD TEXT FIELD Display Label TO CUSTOMERS WITH DEFAULT \"Fish and Chips, Inc.\"  "))
    }

    @Test fun matchesExactMultiwordScreensAndFieldsWithoutLosingWordsAroundTo() {
        val scoped = spec.copy(parents = "Customer Accounts", children = "Visits with Default Plans",
            parentFields = listOf(name, RecordField("send_to_address", ArgumentType.TEXT)),
            childFields = listOf(service, amount, RecordField("unit_price", ArgumentType.DECIMAL)))
        assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN, RecordField("public_note", ArgumentType.TEXT), "No Note Yet"),
            linkedEditRequest(scoped, "Add a text field called Public Note to Visits with Default Plans with default No Note Yet"))
        assertEquals(LinkedEdit.Rename(LinkedLevel.PARENTS, "send_to_address", "mailing_address"),
            linkedEditRequest(scoped, "Rename Send To Address to Mailing Address in Customer Accounts"))
        assertEquals(LinkedEdit.Rename(LinkedLevel.CHILDREN, "unit_price", "unit_fee"),
            linkedEditRequest(scoped, "Rename Unit Price to Unit Fee in visits with default plans"))
        for (name in listOf("Customer", "Customers", "Accounts", "Old Customer Accounts")) {
            assertThrows(IllegalArgumentException::class.java) {
                linkedEditRequest(scoped, "Add text field phone to $name with default Unknown")
            }
        }
    }

    @Test fun renamingAnIdenticalFieldNameTargetsOnlyTheRequestedScreen() {
        val parentEdit = linkedEditRequest(spec, "Rename amount to fee in Customers")
        val childEdit = linkedEditRequest(spec, "Rename amount to fee in Visits")
        assertEquals(LinkedEdit.Rename(LinkedLevel.PARENTS, "amount", "fee"), parentEdit)
        assertEquals(LinkedEdit.Rename(LinkedLevel.CHILDREN, "amount", "fee"), childEdit)
        val design = linkedDefinition("Salon", spec)
        val parent = requireNotNull(design.editedLinkedDesign(parentEdit).linked)
        val child = requireNotNull(design.editedLinkedDesign(childEdit).linked)
        assertEquals(spec.childFields, parent.childFields)
        assertEquals("amount", parent.formula)
        assertEquals(spec.parentFields, child.parentFields)
        assertEquals("fee", child.formula)
    }

    @Test fun setsOrRemovesTotalsUsingValidatedChildArithmetic() {
        val billable = spec.copy(childFields = spec.childFields + hours + rate.copy(name = "hourly_rate"))
        val formula = LinkedEdit.Formula("hours * rate")
        assertEquals(formula, linkedEditRequest(billable, "Change total to hours times rate"))
        assertEquals(formula, linkedEditRequest(billable, "Change total to hours*rate"))
        assertEquals(LinkedEdit.Formula("(hours * hourly_rate) + 2.5"),
            linkedEditRequest(billable, "Change the total to (hours multiplied by hourly rate) plus 2.5"))
        assertEquals(LinkedEdit.Formula(null), linkedEditRequest(billable, "Remove total"))
        val after = linkedDefinition("Salon", billable).editedLinkedDesign(formula).linked!!
        assertEquals("13.50", after.value(mapOf("hours" to "1.5", "rate" to "9.00")))
        assertEquals(billable.childFields, after.childFields)
    }

    @Test fun rejectsDefaultsAndEditsThatCannotBeReviewedAgainstTheSchema() {
        val full = spec.copy(parentFields = listOf(name) + (1..5).map { RecordField("label_$it", ArgumentType.TEXT) })
        val invalid = listOf(
            spec to "Add decimal field hours to Visits with default -1",
            spec to "Add decimal field hours to Visits with default 1.234",
            spec to "Add date field visit date to Visits with default 2025-02-29",
            spec to "Add text field phone to Customers with default \"\"",
            spec to "Add text field phone to Customers with default ${"x".repeat(121)}",
            spec to "Add number field hours to Visits with default 0",
            spec to "Add text field amount to Customers with default Unknown",
            full to "Add text field phone to Customers with default Unknown",
            spec to "Rename phone to contact in Customers",
            spec to "Rename amount to service in Visits",
            spec to "Rename amount to amount in Visits",
            spec to "Rename amount to 1fee in Visits",
            spec to "Change total to rate / 0",
            spec to "Change total to name + rate",
            spec to "Change total to service + rate",
            spec to "Change total to missing + rate",
            spec to "Change total to 1 + 2",
            spec to "Change total to amount",
            spec.copy(formula = null) to "Remove total",
        )
        for ((design, request) in invalid) {
            val error = assertThrows(request, IllegalArgumentException::class.java) { linkedEditRequest(design, request) }
            assertFalse(error.message.isNullOrBlank())
        }
    }

    @Test fun rejectsUnrelatedCombinedAndPartlyValidCommands() {
        val invalid = listOf(
            "Open Visits", "Create a tracker", "Delete Customers", "Remove phone in Customers",
            "Add text field phone to Customers", "Add text field phone to Customers with default",
            "Add text field phone to Customers with default Unknown and remove total",
            "Add text field phone to Customers with default Unknown; remove total",
            "Add text field phone to Customers with default Unknown remove total",
            "Add text field phone to Customers with default \"Unknown\" then remove total",
            "Add text field phone and contact to Customers with default Unknown",
            "Rename amount to fee in Visits and remove total",
            "Rename amount to fee and remove total in Visits",
            "Change total to rate; send it",
            "Change total to rate and remove total",
            "Change total to rate per Customer",
            "Remove total then send the data",
            "Remove total\n", "Remove total\u202E", "x".repeat(513),
        )
        for (request in invalid) {
            assertThrows(request, IllegalArgumentException::class.java) { linkedEditRequest(spec, request) }
        }
    }
}
