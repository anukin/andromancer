package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class RelatedDesignTest {
    private val first = BusinessBuilder("Build a studio app. Track artists and sessions with a fee.").draft!!.design
    private val fields = listOf(RecordField("item", ArgumentType.TEXT), RecordField("cost", ArgumentType.DECIMAL))
    private val materials = RelatedScreen("Materials", 1, fields, "cost")
    private fun attach(source: Definition, list: RelatedScreen = materials) =
        source.editedLinkedDesign(LinkedEdit.Related(list))

    @Test fun immutableAppendOnlyListsCannotRebindExistingRowsOrReuseAnUnavailableSlot() {
        val mutable = fields.toMutableList()
        val next = attach(first, materials.copy(fields = mutable))
        mutable.clear()
        assertEquals(fields, next.linked!!.related.single().fields)
        val saved = next.linked!!.related.single()
        assertThrows(IllegalArgumentException::class.java) { saved.value(mapOf("cost" to "2.345")) }
        assertEquals("2.35", saved.value(mapOf("cost" to "2.35")))
        assertEquals("2.35", saved.copy(formula = "cost * 0.5").value(mapOf("cost" to "4.69")))
        for (bad in listOf(materials.copy(owner = 2), materials.copy(owner = 3), materials.copy(owner = -1),
            materials.copy(label = "Sessions"), materials.copy(label = "artist"), materials.copy(formula = "fee"),
            materials.copy(fields = fields.reversed()), materials.copy(formula = "item"), materials.copy(fields = fields + fields))) {
            assertThrows(IllegalArgumentException::class.java) { attach(first, bad) }
        }
        val nested = attach(next, materials.copy(label = "Batches", owner = 3))
        val last = attach(nested, materials.copy(label = "Readings", owner = 4))
        assertThrows(IllegalArgumentException::class.java) { attach(last, materials.copy(label = "More")) }
        val rebound = attach(first, materials.copy(owner = 0))
        for (bad in listOf(first, rebound, last)) {
            assertThrows(IllegalArgumentException::class.java) { checkLinkedProgression(next, bad) }
        }
        val detail = LinkedDetails("Invoices", fields, "cost")
        val third = last.editedLinkedDesign(LinkedEdit.Attach(detail))
        checkLinkedProgression(last, third)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), third.linked!!.listNames().keys.toList())
        assertEquals(listOf(4 to "Batches"), third.linked!!.relatedChildren(3))
        assertEquals(third, parseDefinition(encodeDefinition(third)))
    }

    @Test fun malformedOrDowngradedDefinitionsCannotSneakInNewOwners() {
        val raw = encodeDefinition(attach(first))
        assertTrue(raw.contains("\"version\":13"))
        for (broken in listOf(raw.replace("\"version\":13", "\"version\":12"),
            raw.replace("\"owner\":1", "\"owner\":1.0"), raw.replace("\"owner\":1", "\"owner\":2"),
            raw.replace("\"owner\":1", "\"owner\":3"), raw.replace("\"owner\":1", "\"owner\":\"1\""),
            raw.replace("\"owner\":1", "\"owner\":1,\"owner\":0"))) {
            assertNotEquals(raw, broken)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(broken) }
        }
    }

    @Test fun aPlannerCanSuggestSessionFieldsButCannotReassignAList() {
        val statement = "Build a studio app. Track artists and sessions with a fee. " +
            "Add a Materials list under Sessions with item and cost. Total cost per session."
        val plan = requireNotNull(BusinessBuilder(statement, PhoneModel.QWEN3).generating)
        assertFalse("Materials" in plan.prompt)
        val proposal = plan.review("Pine|Owners|Jobs|region|topic|-|COST")
        val spec = proposal.design.linked!!
        assertEquals("fee", spec.formula)
        assertEquals(materials, spec.related.single())
        for (text in listOf("Add a Materials list under Jobs with item and cost.",
            "Add a list called Reports under Artists with cost.",
            "Add a list called Costs under Sessions with item and price. Total price per artist.",
            "Add a list called Names under Artists with name and send invoice.")) {
            assertThrows(text, IllegalArgumentException::class.java) { linkedEditRequest(first.linked!!, text) }
        }
    }
}
