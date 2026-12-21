package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessCalculationTest {
    private val start = "Build a business app called Cedar. Track customers and jobs. "

    @Test fun threeOwnerInputsAndInvoiceUseTheSameArithmetic() {
        val words = start + "Calculate the total as hours times rate plus materials. " +
            "Create invoices automatically. Show weekly earnings."
        val local = requireNotNull((linkedTool(words) as? BusinessBuilder)?.draft?.design)
        val spec = requireNotNull(local.linked)
        assertEquals("hours * rate + materials", spec.formula)
        assertEquals(listOf("hours", "rate", "materials"),
            spec.childFields.filter { it.type == ArgumentType.DECIMAL }.map { it.name })
        assertEquals("43.13", spec.value(mapOf("hours" to "1.25", "rate" to "30.50", "materials" to "5")))
        assertEquals(CALCULATED_AMOUNT, spec.automation?.mappings?.last()?.source)
        assertEquals(CALCULATED_AMOUNT, spec.charts.single().field)
        assertEquals(local, parseDefinition(encodeDefinition(local)))
    }

    @Test fun nonProductTotalsFlowToInvoicesAndCannotBorrowSingleFieldRollups() {
        val words = start + "Total = (labor + parts) / 2. Create invoices automatically."
        val spec = requireNotNull(BusinessBuilder(words).draft?.design?.linked)
        assertEquals(CALCULATED_AMOUNT, spec.automation?.mappings?.last()?.source)
        assertEquals("7.51", spec.value(mapOf("labor" to "10.00", "parts" to "5.01")))
        assertNotNull(BusinessBuilder("$words Show uninvoiced totals.").issue)
    }

    @Test fun aRuleCanAdjustAnExpressionAndRenameJustOneDependency() {
        val words = start + "Total = (labor + labor_extra) * 1.05. " +
            "When delivered, add 7.5% to the total every 2 matches. Create invoices automatically."
        val app = requireNotNull(BusinessBuilder(words).draft?.design)
        val spec = requireNotNull(app.linked)
        val rule = requireNotNull(spec.rule)
        assertEquals(RuleEffect.SURCHARGE, rule.effect)
        assertEquals("net", spec.formula)
        assertEquals("delivered", spec.automation?.condition?.operand)
        assertEquals("net", spec.automation?.mappings?.last()?.source)
        val row = mapOf("status" to "delivered", "labor" to "8.25", "labor_extra" to "1.75")
        assertEquals("10.50", rule.evaluate(spec.childFields, row, 0).proposed)
        assertEquals("11.29", rule.evaluate(spec.childFields, row, 1).proposed)
        val renamed = app.editedLinkedDesign(LinkedEdit.Rename(LinkedLevel.CHILDREN, "labor", "work"))
        assertEquals("(work + labor_extra) * 1.05", renamed.linked?.rule?.source)
        checkLinkedProgression(app, renamed)
        assertEquals(renamed, parseDefinition(encodeDefinition(renamed)))
    }

    @Test fun invalidMathAndPartialRulesStopBothBuildersBeforeGeneration() {
        for (suffix in listOf("Total = hours / 0.", "Use formula price + .", "Total = 12.00.",
            "Total = rate * hours + extras + parts.", "Total = fee + date.", "Total = contact_name + 1.",
            "Total = hours. Total = price.", "Total = price + delete_all.", "Total = 8 + phone.",
            "Total = price * quantity. When completed, add 5% to the total only on Sundays.",
            "Total = fee. When completed, add 5 to the total. Apply 5% off every visit.",
            "Total = hours * rate + parts. Take 5% off every other job.",
            "Total = labor + parts. When completed, subtract 5 from the total every 0 matches.")) {
            for (model in listOf(null, PhoneModel.QWEN3)) {
                val tool = BusinessBuilder(start + suffix, model)
                assertNotNull(suffix, tool.issue)
                assertNull(suffix, tool.generating)
                assertNull(suffix, tool.draft)
            }
        }
    }

    @Test fun explicitCalculationWinsWhenQwenSuggestsAnotherPriceOrRepeatsAField() {
        val words = start + "Use formula hours * rate + materials."
        val planner = requireNotNull(BusinessBuilder(words, PhoneModel.QWEN3).generating)
        assertTrue("Cedar" in planner.prompt)
        assertFalse("materials" in planner.prompt)
        val result = planner.review("Other|Other Owners|Other Entries|region|materials|task|PRICE")
        assertEquals("hours * rate + materials", result.design.linked?.formula)
        assertEquals(listOf("task", "date", "status", "hours", "rate", "materials"),
            result.design.linked?.childFields?.map { it.name })
        assertTrue(result.corrections.isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            planner.review("Other|Owners|Entries|region|materials|contact_name|ITEMS")
        }
    }

    @Test fun existingScreenCanReceiveAnArithmeticRuleByCommand() {
        val app = requireNotNull(BusinessBuilder(start + "Use hours and rate. Give 10% off every other job.").draft?.design)
        val before = requireNotNull(app.linked)
        val edit = linkedEditRequest(before,
            "For Jobs when status is completed add 2.50 to hours * rate + 4 into net every 2 matches")
        val result = app.editedLinkedDesign(edit)
        assertEquals("hours * rate + 4", result.linked?.rule?.source)
        assertEquals(RuleEffect.ADD, result.linked?.rule?.effect)
        checkLinkedProgression(app, result)
        val encoded = encodeDefinition(result)
        assertTrue("\"version\":14" in encoded)
        assertThrows(IllegalArgumentException::class.java) {
            parseDefinition(encoded.replace("\"version\":14", "\"version\":11"))
        }
    }
}
