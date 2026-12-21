package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedDerivedAmountTest {
    private val fields = listOf(
        RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
        RecordField("quantity", ArgumentType.DECIMAL), RecordField("price", ArgumentType.DECIMAL),
        RecordField("net", ArgumentType.DECIMAL),
    )
    private val condition = RuleCondition("status", RuleComparison.EQ, "completed")
    private val rule = LinkedRule(condition, "quantity * price", "net", RuleEffect.DISCOUNT, "10.00", 5)
    private val row = mapOf("service" to "Cut", "status" to "Completed", "quantity" to "0.35", "price" to "0.30")
    private val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", fields, "net + quantity * price", LinkedDetails("Invoices",
            listOf(RecordField("label", ArgumentType.TEXT), RecordField("amount", ArgumentType.DECIMAL)), "amount"))
    private val recipe = LinkedAutomation(condition,
        listOf(AutomationMapping("label", "service"), AutomationMapping("amount", "@total")))

    @Test fun productRoundsBeforeDiscountAndBothInputsAffectTheGross() {
        val pricing = rule.checked(fields)
        assertEquals(RuleResult("0.11", "0.11", 4, false), pricing.evaluate(fields, row, 3))
        assertEquals(RuleResult("0.11", "0.10", 5, true), pricing.evaluate(fields, row, 4))
        assertEquals("0.12", pricing.evaluate(fields, row + ("quantity" to "0.40"), 3).proposed)
        assertEquals("0.14", pricing.evaluate(fields, row + ("price" to "0.40"), 3).proposed)
    }

    @Test fun invalidSourcesAndOutOfRangeProductsAreRejected() {
        for (source in listOf("quantity*price", "quantity  * price", "quantity * quantity", "price * net",
            "quantity * status", "quantity + price", "quantity * 2", "quantity * price * net")) {
            assertThrows(IllegalArgumentException::class.java) { rule.copy(source = source).checked(fields) }
        }
        val pricing = rule.checked(fields)
        val oversized = row + mapOf("quantity" to "999999999.99", "price" to "2.00")
        assertThrows(IllegalArgumentException::class.java) { pricing.evaluate(fields, oversized, 0) }
        assertThrows(IllegalArgumentException::class.java) {
            pricing.copy(amount = "100.00").evaluate(fields, oversized, 4)
        }
    }

    @Test fun renamingEitherFactorKeepsTheRuleAndFormulaInTheSameRevision() {
        val original = linkedDefinition("Studio", spec.copy(rule = rule))
        val first = original.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "quantity", "hours"))
        val second = first.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "price", "rate"))
        checkLinkedProgression(original, first)
        checkLinkedProgression(first, second)
        assertEquals("hours * rate", second.linked?.rule?.source)
        assertEquals("net + hours * rate", second.linked?.formula)
        assertEquals(second, parseDefinition(encodeDefinition(second)))
    }

    @Test fun calculatedMappingRequiresAFormulaAndSurvivesRoundTripWithOrdinaryMappings() {
        val design = linkedDefinition("Studio", spec.copy(automation = recipe))
        val restored = requireNotNull(parseDefinition(encodeDefinition(design)).linked)
        val automation = requireNotNull(restored.automation)
        assertEquals(design.linked, restored)
        assertEquals(recipe.mappings, automation.mappings)
        assertTrue(automation.describe(restored).contains("Calculated total"))
        assertEquals("@total", automation.renamed(LinkedLevel.CHILDREN, "net", "charge").mappings[1].source)
        assertThrows(IllegalArgumentException::class.java) { recipe.checked(spec.copy(formula = null)) }
        assertThrows(IllegalArgumentException::class.java) {
            recipe.copy(mappings = listOf(AutomationMapping("label", "@total"),
                AutomationMapping("amount", "net"))).checked(spec)
        }
    }
}
