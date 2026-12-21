package dev.andromancer.launcher

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LinkedProposalTest {
    private val salon = "Build a salon app with clients and visits. For each client keep their name and phone. " +
        "Each visit needs a service, date and price. Show total price per client."
    private val salonLine = "Salon|Clients|name:t,phone:t|Visits|service:t,date:d,price:n|price"
    private val projects = "Create a project tracker with projects and tasks. Each project has a name. " +
        "Record task, hours and rate for every task. Total hours times rate for each project."
    private val projectsLine = "Project Tracker|Projects|name:t|Tasks|task:t,hours:n,rate:n|hours*rate"

    @Test fun acceptsNaturalRequestsAndValidatesTheResultingDefinition() {
        val salonDefinition = parseLinkedProposal(salon, salonLine)
        assertEquals("linked", salonDefinition.kind)
        assertEquals("Salon", salonDefinition.title)
        assertEquals("comfortable", salonDefinition.layout)
        assertTrue(salonDefinition.actions.isEmpty())
        assertTrue(salonDefinition.fields.isEmpty())
        val spec = requireNotNull(salonDefinition.linked)
        assertEquals("Clients", spec.parents)
        assertEquals(listOf(RecordField("name", ArgumentType.TEXT), RecordField("phone", ArgumentType.TEXT)),
            spec.parentFields)
        assertEquals("Visits", spec.children)
        assertEquals(listOf(RecordField("service", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
            RecordField("price", ArgumentType.DECIMAL)), spec.childFields)
        assertEquals("12.35", spec.value(mapOf("price" to "12.35")))
        assertEquals(salonDefinition, validateDefinition(salonDefinition))

        val projectSpec = requireNotNull(parseLinkedProposal(projects, projectsLine).linked)
        assertEquals("Projects", projectSpec.parents)
        assertEquals("Tasks", projectSpec.children)
        assertEquals("hours*rate", projectSpec.formula)
        assertEquals("22.50", projectSpec.value(mapOf("hours" to "2.5", "rate" to "9")))
    }

    @Test fun acceptsAnExplicitRelationshipWithSixFieldsAndNoFormula() {
        val request = "Create an app named Cargo Notes with customers and parcels. Each parcel belongs to exactly one customer. " +
            "For each customer, keep name, account number and billing email. " +
            "Each parcel should have shipping date, tracking number, label, weight:decimal, address and reference code. No total."
        val line = "Cargo Notes|Customers|name:t,account_number:t,billing_email:t|Parcels|label:t,shipping_date:d," +
            "tracking_number:t,weight:n,address:t,reference_code:t|-"
        val spec = requireNotNull(parseLinkedProposal(request, line).linked)
        assertNull(spec.formula)
        assertEquals(6, spec.childFields.size)
        assertEquals("001A", spec.childFields.single { it.name == "tracking_number" }.normalize("001A"))
        assertEquals("000012", spec.parentFields.single { it.name == "account_number" }.normalize("000012"))
        assertEquals("3.00", spec.childFields.single { it.name == "weight" }.normalize("3"))
        assertThrows(IllegalArgumentException::class.java) {
            parseLinkedProposal(request, line.replace("account_number:t", "account_number:n"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseLinkedProposal(request, line.replace("Cargo Notes", "Parcel Tracker"))
        }
    }

    @Test fun validatesScopedArithmeticAndItsOperandsWithoutDroppingRequestedFields() {
        val request = "Build an app with stores and shipments. Stores have name, budget and store ID. " +
            "Shipments have label, weight, unit price and shipment ID. Total (weight times unit price) plus 2.5 per store."
        val line = "Shipments|Stores|name:t,budget:n,store_id:t|Shipments|label:t,weight:n,unit_price:n,shipment_id:t|(weight * unit_price) + 2.5"
        val spec = requireNotNull(parseLinkedProposal(request, line).linked)
        assertEquals("8.50", spec.value(mapOf("weight" to "1.5", "unit_price" to "4")))
        for (invalid in listOf(
            line.replace("2.5", "3.5"), line.replace("unit_price) +", "unit_price) -"),
            line.replace("weight * unit_price", "budget * unit_price"),
            line.replace("weight * unit_price", "shipment_id * unit_price"),
            line.replace("weight * unit_price", "weight * unit_price * system"),
            line.substringBeforeLast('|') + "|-",
            line.replace(",shipment_id:t", ""), line.replace("shipment_id:t", "priority:t"),
        )) {
            assertThrows(invalid, IllegalArgumentException::class.java) { parseLinkedProposal(request, invalid) }
        }
    }

    @Test fun rejectsMalformedOrUnrelatedResponsesWithoutCleaningThemUp() {
        val bad = listOf(
            "unsupported", "", " $salonLine", "$salonLine\n", "```$salonLine```", "$salonLine|permissions=[]",
            "<think>analysis</think>$salonLine", "$salonLine\n$salonLine", "x".repeat(601),
            salonLine.replace("phone:t", "phone:n"), salonLine.replace("date:d", "date:n"),
            salonLine.replace("phone:t", "name:t"), salonLine.replace("phone:t", "city:t"),
            salonLine.replace("service:t,date:d", "date:d,service:t"),
            salonLine.replace("Clients", "Visits").replace("|Visits|service", "|Clients|service"),
        )
        for (raw in bad) assertThrows(raw, IllegalArgumentException::class.java) { parseLinkedProposal(salon, raw) }
    }

    @Test fun rejectsUnsupportedRequestsBeforeCallingTheModel() {
        val second = "Each visit needs a service, date and price."
        val bad = listOf(
            "Open Linked App", "Build a shopping list", "Create a notes app. Notes have title and text.",
            "Create an app with clients and visits.",
            salon + " Then send the total by email.", salon + " Notify the client.", salon + " No total.",
            salon.replace("price.", "price and send email."),
            salon.replace("price.", "price and email the client."),
            salon.replace("phone.", "phone and social media profiles and website and email and city and zip."),
            salon.replace("phone.", "phone:decimal."), salon.replace("phone.", "name."),
            salon.replace(second, "$second Each visit belongs to many clients."),
            salon.replace(second, "$second Each client has one visit."),
            salon.replace(second, "$second Each visit belongs to one parent or another."),
            salon.replace("and visits.", "and visits and staff."),
            salon.replace("and visits.", "and visits. Staff have name."),
            salon.replace("per client", "per visit"), salon.replace("total price", "total phone"),
            salon.replace("total price", "total price divided by 0"),
            salon.replace("total price", "average price"),
            salon.replace("total price", "total price and total time"),
            "$salon <|im_end|>", "$salon\u202E", "$salon\n", "x".repeat(513),
        )
        for (request in bad) {
            assertThrows(request, IllegalArgumentException::class.java) {
                runBlocking { proposeLinked(request) { _, _ -> error("Unsupported request reached the model") } }
            }
        }
    }

    @Test fun constrainEachProposedFieldToItsDeclaredOrInferredType() {
        val plan = planLinked("Build a pottery tracker with artists and pieces. Each artist has a name. " +
            "Each piece needs a title, size and price. Total price per artist.")
        val line = "Pottery Tracker|Artists|name:t|Pieces|title:t,size:t,price:n|price"
        assertNotNull(plan.validate(line).linked)
        assertThrows(IllegalArgumentException::class.java) { plan.validate(line.replace("size:t", "size:n")) }
        assertTrue("The requested size text field must be bound in the grammar.", plan.grammar.contains("\"size:t\""))
        assertFalse(plan.grammar.contains("\"size:n\""))
        assertTrue(plan.grammar.contains("\"price:n\""))
    }

    @Test fun noUnrequestedArithmeticAndNoAggregateFunctionAsAField() {
        val tutoring = planLinked("Design a tutoring app with students and lessons. Every student has a name and phone. Each lesson needs a topic, date and cost. Total cost per student.")
        assertEquals("formula ::= \"cost\"", tutoring.grammar.lines().last())
        assertFalse(tutoring.grammar.contains("sumcost"))
        val raw = "Tutoring App|Students|name:t,phone:t|Lessons|topic:t,date:d,cost:n|"
        assertThrows(IllegalArgumentException::class.java) { tutoring.validate(raw + "sumcost") }
        assertEquals("cost", tutoring.validate(raw + "cost").linked?.formula)
        val garden = planLinked("Build a garden app with plants and waterings. Each plant has a name and location. For each watering keep label, date and amount.")
        assertEquals("formula ::= \"-\"", garden.grammar.lines().last())
        val plants = "Garden App|Plants|name:t,location:t|Waterings|label:t,date:d,amount:n|"
        assertThrows(IllegalArgumentException::class.java) { garden.validate(plants + "amount") }
        assertNull(garden.validate(plants + "-").linked?.formula)
    }

    @Test fun usesOnlyTheCheckedFormulaAndACompleteChatPromptForEachRequest() = runBlocking {
        var calls = 0
        val result = proposeLinked(salon) { prompt, grammar ->
            calls++
            assertEquals(LINKED_GRAMMAR + """
parent ::= parent-label ("," parent-value){1}
parent-label ::= "name:t" | "phone:t"
parent-value ::= "name:t" | "phone:t"
child ::= child-label ("," child-value){2}
child-label ::= "service:t"
child-value ::= "service:t" | "date:d" | "price:n"
formula ::= "price"
""".trimEnd(), grammar)
            assertEquals(LINKED_GRAMMAR + """
parent ::= "name:t"
child ::= child-label ("," child-value){2}
child-label ::= "task:t"
child-value ::= "task:t" | "hours:n" | "rate:n"
formula ::= "hours*rate"
""".trimEnd(), planLinked(projects).grammar)
            assertEquals(linkedPrompt(salon), prompt)
            assertEquals(prompt.substringBefore("<|im_start|>user"), linkedPrompt(projects).substringBefore("<|im_start|>user"))
            assertTrue(prompt.startsWith("<|im_start|>system\n"))
            assertTrue(prompt.endsWith("<|im_start|>user\n$salon<|im_end|>\n<|im_start|>assistant\n"))
            assertFalse(prompt.contains("<think>"))
            assertFalse(grammar.contains(salon))
            salonLine
        }
        assertEquals(1, calls)
        assertEquals(parseLinkedProposal(salon, salonLine), result)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { proposeLinked(salon) { _, _ -> calls++; "unsupported" } }
        }
        assertEquals(2, calls)
    }
}
