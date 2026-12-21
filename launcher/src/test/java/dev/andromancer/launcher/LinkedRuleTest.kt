package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedRuleTest {
    private val starter = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val spec = requireNotNull(starter.linked)
    private val fields = spec.childFields
    private val condition = RuleCondition("status", RuleComparison.EQ, "completed")
    private val rule = LinkedRule(condition, "fee", "net", RuleEffect.DISCOUNT, "10", 5).checked(fields)
    private val record = mapOf("service" to "Cut", "status" to "Completed", "fee" to "70.00")

    @Test fun localStarterLeavesPricingUpToTheOwner() {
        assertEquals("Spruce", starter.title)
        assertFalse(spec.hasRule)
        assertEquals("net", spec.formula)
        assertEquals("amount", spec.details?.formula)
        assertEquals(listOf("service", "status", "fee", "net"), fields.map { it.name })
        val changed = starter.editedLinkedDesign(LinkedEdit.Rule(LinkedLevel.CHILDREN, rule))
        assertEquals(changed, parseDefinition(encodeDefinition(changed)))
        assertEquals("63.00", changed.linked?.value(record + ("net" to rule.evaluate(fields, record, 4).proposed)))
    }

    @Test fun matchingCountsAndPricesAreExactAtBoundaries() {
        assertEquals(RuleResult("70.00", "70.00", null, false), rule.evaluate(fields, record + ("status" to "cancelled"), 4))
        assertEquals(RuleResult("70.00", "70.00", 4, false), rule.evaluate(fields, record, 3))
        assertEquals(RuleResult("70.00", "63.00", 5, true), rule.evaluate(fields, record, 4))
        assertEquals(RuleResult("70.00", "63.00", 10, true), rule.evaluate(fields, record, 9))
        assertEquals("0.04", rule.evaluate(fields, record + ("fee" to "0.05"), 4).proposed)
        assertEquals("0.00", rule.copy(amount = "100.00").evaluate(fields, record, 4).proposed)
        assertEquals("63.00", rule.copy(every = 10000).evaluate(fields, record, 9999).proposed)
        for (count in listOf(-1, 10000)) assertThrows(IllegalArgumentException::class.java) { rule.evaluate(fields, record, count) }
    }

    @Test fun allEffectsUseTheUndiscountedSourceAndRejectInvalidResults() {
        for ((action, expected) in mapOf(RuleEffect.DISCOUNT to "63.00", RuleEffect.SURCHARGE to "77.00",
            RuleEffect.SUBTRACT to "60.00", RuleEffect.ADD to "80.00", RuleEffect.SET to "10.00")) {
            assertEquals(expected, rule.copy(effect = action).evaluate(fields, record + ("net" to "1.00"), 4).proposed)
        }
        assertThrows(IllegalArgumentException::class.java) {
            rule.copy(effect = RuleEffect.SUBTRACT).evaluate(fields, record + ("fee" to "9.99"), 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            rule.copy(effect = RuleEffect.ADD).evaluate(fields, record + ("fee" to "999999999.99"), 4)
        }
    }

    @Test fun typedComparisonsUseCanonicalDatesDecimalsAndCaseInsensitiveText() {
        val more = fields + RecordField("day", ArgumentType.DATE)
        val row = record + ("day" to "2028-02-29")
        fun match(key: String, op: RuleComparison, operand: String) =
            RuleCondition(key, op, operand).checked(more).matches(more, row)
        assertTrue(match("status", RuleComparison.EQ, " completed "))
        assertFalse(match("status", RuleComparison.NE, "completed"))
        assertTrue(match("day", RuleComparison.LT, "2028-03-01"))
        assertTrue(match("day", RuleComparison.GE, "2028-02-29"))
        assertTrue(match("fee", RuleComparison.LE, "70"))
        assertTrue(match("fee", RuleComparison.GT, "9.99"))
        assertFalse(match("fee", RuleComparison.GT, "70.0"))
        assertThrows(IllegalArgumentException::class.java) { match("status", RuleComparison.LE, "done") }
        assertThrows(IllegalArgumentException::class.java) { match("day", RuleComparison.EQ, "2027-02-29") }
    }

    @Test fun invalidOrCircularRulesAndVersionDowngradesFailClosed() {
        for (invalid in listOf(rule.copy(every = 0), rule.copy(every = 10001), rule.copy(amount = "100.01"),
            rule.copy(amount = "0"), rule.copy(amount = "1e2"), rule.copy(output = "status"), rule.copy(source = "net"),
            rule.copy(condition = condition.copy(field = "net", operand = "1")))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.checked(fields) }
        }
        val encoded = encodeDefinition(starter.editedLinkedDesign(LinkedEdit.Rule(LinkedLevel.CHILDREN,
            rule.copy(condition = condition.copy(operand = "A|B")))))
        assertEquals("A|B", parseDefinition(encoded).linked?.rule?.condition?.operand)
        for (bad in listOf(encoded.replace("\"version\":7", "\"version\":6"),
            encoded.replace("|5|", "|05|"), encoded.replace("DISCOUNT", "SEND"),
            encoded.replace("10.00|", "10|"), encoded.replace("\"rule\"", "\"detailRule\""))) {
            assertNotEquals(encoded, bad)
            assertThrows(IllegalArgumentException::class.java) { parseDefinition(bad) }
        }
    }
}
