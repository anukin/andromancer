package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedChainIntegrationTest {
    private val request = "Make a salon app with clients, visits and invoices. Suggest fields. Total charge per client. Total amount per visit."
    private val explicit = "Make an app called Ledger with customers, appointments and invoices. Customers have name. Appointments have service, date and fee. Invoices have label and amount. Total fee per customer. Total amount per appointment."
    private val valid = "name,phone|service,date|reference,date"
    private val plan = planLinked(request)
    private val spec = requireNotNull(plan.validate(valid).linked)

    @Test fun usesTheSavedReviewForAnExplicitDesignAndRequiresQwenForSuggestions() {
        for (model in listOf(null, PhoneModel.QWEN3, PhoneModel.DROID)) {
            val local = linkedTool(explicit, model) as LinkedTool
            assertEquals("Ledger", local.initial?.title)
            assertEquals("Invoices", local.initial?.linked?.details?.label)
            assertEquals("fee", local.initial?.linked?.formula)
            assertEquals("amount", local.initial?.linked?.details?.formula)
            assertSame(local.reviewed, local.initial)
            val unsupported = linkedTool("$explicit Then send it by email.", model) as LinkedTool
            assertNull(unsupported.reviewed)
            assertNotNull(unsupported.message)
            val guided = linkedTool(request, model)
            if (model == PhoneModel.QWEN3) assertTrue(guided is LinkedModelTool)
            else {
                assertNull((guided as LinkedTool).reviewed)
                assertTrue(requireNotNull(guided.message).contains("Qwen3"))
            }
        }
        val named = "Make an app called Workshop with customers, jobs and payments. Suggest fields. Total fee per customer. Total amount per job."
        assertTrue(linkedTool(named, PhoneModel.QWEN3) is LinkedModelTool)
        assertNull(linkedTool("Make a form with name, date and cost fields.", PhoneModel.QWEN3))
    }

    @Test fun constrainedFieldsAndTotalsStayWithTheirScreen() {
        val prefix = trustedInstructions(plan.prompt, plan.example)
        assertTrue(prefix.isNotEmpty())
        assertFalse(prefix.contains("Salon app"))
        assertTrue(plan.prompt.contains("Salon app. Clients > Visits > Invoices."))
        assertFalse(plan.prompt.contains("Total charge per client"))
        assertFalse(plan.grammar.contains("Salon"))
        assertFalse(plan.grammar.contains("\"quantity\""))
        assertTrue(plan.grammar.contains("\"reference\""))
        assertEquals("Clients", spec.parents)
        assertEquals("Visits", spec.children)
        assertEquals("Invoices", spec.details?.label)
        assertEquals(listOf("name", "phone"), spec.parentFields.map { it.name })
        assertEquals(listOf("service", "date", "charge"), spec.childFields.map { it.name })
        assertEquals(listOf("reference", "date", "amount"), spec.details?.fields?.map { it.name })
        assertEquals("19.50", spec.value(mapOf("charge" to "19.50")))
        assertEquals("2.25", spec.detailSpec().value(mapOf("amount" to "2.25")))
        val one = planLinked(request.replace("Total charge per client. ", "")).validate(valid).linked!!
        assertNull(one.formula)
        assertEquals("amount", one.details?.formula)
        assertFalse(one.childFields.any { it.name == "charge" })
        val none = planLinked(request.substringBefore(" Total")).validate(valid).linked!!
        assertNull(none.formula)
        assertNull(none.details?.formula)
        assertEquals(2, none.details?.fields?.size)
    }

    @Test fun rejectsExtraCommandsMisplacedTotalsAndInvalidGroups() {
        for (bad in listOf("$request Then notify the client.", "$request Total fee per client.",
            request.replace("visit.", "invoice."), request.replace("amount", "payment times rate"),
            request.replace("amount", "phone"), request.replace("invoices", "clients"),
            request.replace("visits", "visits and send emails"), request.replace("invoices", "invoices, items"),
            request.replace("Suggest fields.", "Suggest fields then share it."))) {
            assertThrows(bad, IllegalArgumentException::class.java) { planLinked(bad) }
        }
        for (raw in listOf("name,phone|service,date", "$valid|title,date", "$valid,amount",
            valid.replace("service,", "client,"), valid.replace("reference,", "service_id,"),
            valid.replace("reference,date", "reference,quantity"), valid.replace("service,date", "title,charge"),
            valid.replace("service,date", "date,title"), valid.replace("reference,date", "location,location"),
            " $valid", "$valid\n")) {
            assertThrows(raw, IllegalArgumentException::class.java) { plan.validate(raw) }
        }
    }

    @Test fun textDefaultsAndOrdinarySingleScreenFieldsKeepTheirExistingMeaning() {
        for (design in listOf(spec.copy(details = null), spec)) {
            for (literal in listOf("Under review", "Filed under A", "\"Table under repair.\"")) {
                val field = linkedEditRequest(design, "Add text field status to Visits with default $literal")
                assertEquals(LinkedEdit.Add(LinkedLevel.CHILDREN,
                    RecordField("status", ArgumentType.TEXT), literal.trim('"')), field)
            }
        }
        for (description in listOf("hours, rate and notes", "date, hours and miles", "name, fees and tips")) {
            val single = "Make an app called Timesheet with $description."
            assertNull(single, linkedTool(single, PhoneModel.QWEN3))
        }
    }

    @Test fun proposedFieldsDescribeOneRecordAndLeaveLinksToTheApp() {
        val garage = planLinked("Make an app called Garage with customers, vehicles and repairs. Suggest fields. Total cost per vehicle.")
        assertFalse(garage.grammar.substringAfter("parent ::= ").substringBefore('\n').contains("\"vehicle\""))
        assertTrue(garage.grammar.contains("\"model\""))
        assertThrows(IllegalArgumentException::class.java) {
            garage.validate("name,vehicle|service,date|reference,date")
        }
        val service = requireNotNull(garage.validate("name,phone|make,model|description,date").linked)
        assertEquals(listOf("name", "phone"), service.parentFields.map { it.name })
        assertEquals(listOf("make", "model"), service.childFields.map { it.name })
        assertTrue(service.childFields.all { it.type == ArgumentType.TEXT })
        assertEquals("cost", service.details?.formula)
        val stay = planLinked("Build an app called Guestbook with properties, stays and payments. Suggest fields. Total income per property. Total amount per stay.")
            .validate("name,address|guest,check_in|reference,method").linked!!
        assertEquals(RecordField("check_in", ArgumentType.DATE), stay.childFields[1])
        assertEquals("income", stay.formula)
        assertEquals("amount", stay.details?.formula)
        val example = planLinked("Make an app called Music with bands, artists and albums. Suggest fields.")
        for (wrong in listOf("name,artist|name,phone|title,year", "name,city|name,email|title,artist")) {
            assertThrows(IllegalArgumentException::class.java) { example.validate(wrong) }
        }
        val related = planLinked("Make an app called Shop with studios, jobs and materials. Suggest fields.")
        assertThrows(IllegalArgumentException::class.java) { related.validate("name,city|title,material|name,quantity") }
        assertNotNull(related.validate("name,city|title,date|name,quantity").linked)
    }

    @Test fun navigationKeepsBothSelectionsUntilTheUserStepsBack() {
        val owner = LinkedRow(8, mapOf("name" to "Example"))
        val entry = LinkedRow(35, mapOf("service" to "First visit"))
        val root = LinkedPath()
        assertNull(root.selected)
        val middle = root.open(owner)
        val end = middle.open(entry)
        assertEquals(entry, end.selected)
        assertEquals(owner, end.owner)
        assertEquals(middle, end.up())
        assertEquals(owner, middle.selected)
        assertEquals(root, middle.up())
        assertThrows(IllegalArgumentException::class.java) { LinkedPath(entry = entry) }
        assertThrows(IllegalStateException::class.java) { end.open(entry) }
    }

    @Test fun attachRenameAddAndTargetOnlyTheRequestedFormula() {
        val pair = spec.copy(details = null)
        val attach = linkedEditRequest(pair, "Add Invoices under Visits. Invoices have label and amount. Total amount per visit.") as LinkedEdit.Attach
        assertEquals("Invoices", attach.details.label)
        assertEquals("amount", attach.details.formula)
        assertThrows(IllegalArgumentException::class.java) { linkedEditRequest(spec, "Add Invoices under Visits. Invoices have label and amount. Total amount per visit.") }
        assertEquals(LinkedEdit.Rename(LinkedLevel.DETAILS, "amount", "cost"),
            linkedEditRequest(spec, "Rename amount to cost in Invoices"))
        assertEquals(LinkedEdit.Add(LinkedLevel.DETAILS, RecordField("tax", ArgumentType.DECIMAL), "0"),
            linkedEditRequest(spec, "Add decimal field tax to Invoices with default 0"))
        val other = linkedEditRequest(spec, "Change total for Invoices to amount times 2")
        assertEquals(LinkedEdit.Formula("amount * 2", LinkedLevel.DETAILS), other)
        val updated = linkedDefinition("Example", spec).editedLinkedDesign(other).linked!!
        assertEquals("charge", updated.formula)
        assertEquals("amount * 2", updated.details?.formula)
        assertEquals(LinkedEdit.Formula(null, LinkedLevel.CHILDREN), linkedEditRequest(spec, "Remove total for Visits"))
        assertEquals(LinkedEdit.Formula(null, LinkedLevel.DETAILS), linkedEditRequest(spec, "Remove total for Invoices"))
        for (bad in listOf("Change total to amount", "Remove total", "Remove total for Clients",
            "Change total for Visits to amount", "Change total for Invoices to charge", "Rename phone to cell in Visits",
            "Add Fees under Clients. Fees have label and price.")) {
            assertThrows(bad, IllegalArgumentException::class.java) { linkedEditRequest(spec, bad) }
        }
    }
}
