package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedAutomationTest {
    private val design = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val spec = requireNotNull(design.linked)
    private val recipe = LinkedAutomation(RuleCondition("status", RuleComparison.EQ, "Done | yes"),
        listOf(AutomationMapping("label", "service"), AutomationMapping("amount", "net")))
    private val active = design.editedLinkedDesign(LinkedEdit.Automation(recipe))

    @Test fun canonicalRecipeIsInertAndCannotSmugglePermissionOrBadMappings() {
        val json = encodeDefinition(active)
        assertTrue(json.startsWith("{\"version\":10,"))
        assertTrue(json.contains("\"permissions\":[]"))
        assertTrue(json.contains("status|EQ|label:service,amount:net|Done | yes"))
        assertEquals(active, parseDefinition(json))
        for (bad in listOf(
            json.replace("\"version\":10", "\"version\":9"),
            json.replace("label:service", "label:net"),
            json.replace("label:service,amount:net", "amount:net,label:service"),
            json.replace("amount:net", "amount:net,amount:net"),
            json.replace("status|EQ", "status|GT"),
            json.replace("\"permissions\":[]", "\"permissions\":[\"automation\"]"),
            json.replace("\"permissions\":[]", "\"allow\":true,\"permissions\":[]"),
            json.replace("\"automation\":", "\"automation\":\"bad\",\"automation\":"),
        )) {
            assertNotEquals(json, bad)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        }
    }

    @Test fun numericAndDateConditionsNormalizeAndMappingsUseTheDestinationSchema() {
        val decimal = recipe.copy(condition = RuleCondition("net", RuleComparison.GE, "30"),
            mappings = recipe.mappings.reversed()).checked(spec)
        assertEquals("30.00", decimal.condition.operand)
        assertEquals(recipe.mappings, decimal.mappings)
        val date = RecordField("day", ArgumentType.DATE)
        val withDate = spec.copy(childFields = spec.childFields + date,
            details = requireNotNull(spec.details).let { it.copy(fields = it.fields + date) })
        val next = recipe.copy(condition = RuleCondition("day", RuleComparison.LT, "2028-02-29"),
            mappings = recipe.mappings + AutomationMapping("day", "day"))
        assertEquals(next, next.checked(withDate))
        assertThrows(IllegalArgumentException::class.java) {
            next.copy(condition = next.condition.copy(operand = "2027-02-29")).checked(withDate)
        }
        assertThrows(IllegalArgumentException::class.java) { recipe.checked(withDate) }
        assertThrows(IllegalArgumentException::class.java) { recipe.checked(spec.copy(details = null)) }
        val available = recipe.copy(mappings = recipe.mappings.toMutableList()).checked(spec)
        assertThrows(UnsupportedOperationException::class.java) {
            (available.mappings as MutableList<AutomationMapping>).clear()
        }
    }

    @Test fun aRuleOnTheDestinationAndAnAutomationCannotSilentlyOverrideOneAnother() {
        val detail = requireNotNull(spec.details)
        val price = RecordField("price", ArgumentType.DECIMAL)
        val fields = detail.fields + price
        val rule = LinkedRule(RuleCondition("label", RuleComparison.EQ, "Cut"), "price", "amount",
            RuleEffect.DISCOUNT, "10.00")
        val extended = linkedDefinition("Studio", spec.copy(details = detail.copy(fields = fields)))
        val automated = LinkedEdit.Automation(recipe.copy(mappings = recipe.mappings + AutomationMapping("price", "fee")))
        val priced = LinkedEdit.Rule(LinkedLevel.DETAILS, rule)
        assertThrows(IllegalArgumentException::class.java) {
            extended.editedLinkedDesign(priced).editedLinkedDesign(automated)
        }
        assertThrows(IllegalArgumentException::class.java) {
            extended.editedLinkedDesign(automated).editedLinkedDesign(priced)
        }
        assertThrows(IllegalArgumentException::class.java) {
            active.editedLinkedDesign(LinkedEdit.Add(LinkedLevel.DETAILS, price, "0.00"))
        }
    }

    @Test fun historyRequiresOneChangeAtATimeAndKeepsOtherFeaturesIndependent() {
        val chart = LinkedEdit.Chart(0, LinkedChart("Visits", LinkedLevel.CHILDREN, ChartMetric.COUNT))
        val both = active.editedLinkedDesign(chart)
        checkLinkedProgression(design, active)
        checkLinkedProgression(active, both)
        assertThrows(IllegalArgumentException::class.java) { checkLinkedProgression(design, both) }
        val removed = both.editedLinkedDesign(LinkedEdit.Automation(null))
        checkLinkedProgression(both, removed)
        assertEquals(9, requireNotNull(removed.linked).wireVersion)
        assertEquals(design.editedLinkedDesign(chart), removed)
    }
}
