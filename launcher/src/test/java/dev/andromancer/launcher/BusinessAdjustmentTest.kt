package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class BusinessAdjustmentTest {
    private val book = "Build a business app. Track clients and orders. "
    private val input = mapOf("status" to "completed", "labor" to "10.00", "parts" to "5.01")

    @Test fun anAdjustmentCannotSupplyAnUnknownInvoiceTriggerOrDisappearFromAPrice() {
        for (tail in listOf("Prepare an invoice when signed. Total = fee. When delivered, add 5 to the total.",
            "Prepare an invoice when completed or signed. Total = fee. When completed, add 5 to the total.",
            "When delivered and signed, create invoices. Total = fee. When delivered, add 5 to the total.",
            "Prepare invoices on completion. Total = fee. When delivered, add 5 to the total.",
            "Prepare an invoice when signed. Show weekly earnings for completed orders. Use a fee.",
            "Track orders, total is fee + 5.", "Total = fee. When completed, add 5 to the fee.")) {
            val builder = BusinessBuilder(book + tail, PhoneModel.QWEN3)
            assertNotNull(tail, builder.issue)
            assertNull(tail, builder.generating)
            assertNull(tail, builder.draft)
        }
        val amount = BusinessBuilder(book + "Total = amount. When completed, add 5 to the amount.")
        val rule = requireNotNull(amount.draft?.design?.linked?.rule)
        assertEquals(RuleEffect.ADD, rule.effect)
        assertEquals("5.00", rule.amount)
        val ready = BusinessBuilder(book + "Prepare an invoice when an order is delivered. Total = fee. " +
            "When delivered, add 5 to the total.")
        assertEquals("delivered", ready.draft?.design?.linked?.automation?.condition?.operand)
        val inverse = BusinessBuilder(book + "When delivered, create invoices. Total = fee. When delivered, add 5 to the total.")
        assertEquals("delivered", inverse.draft?.design?.linked?.automation?.condition?.operand)
    }

    @Test fun allOperatorsAndAdjustmentTypesUseDecimalAmountsAndAnExplicitStatus() {
        for ((words, expected) in listOf(
            "add 2.50 to the total" to "10.01", "subtract 2.50 from the total" to "5.01",
            "take 10% off the total" to "6.76", "add 10% to the total" to "8.26",
            "set the total to 12.34" to "12.34",
        )) {
            val builder = BusinessBuilder(book + "Total = (labor plus parts) divided by 2. When completed, $words.")
            val spec = requireNotNull(builder.draft?.design?.linked) { builder.issue ?: words }
            val rule = requireNotNull(spec.rule)
            assertTrue(rule.customSource)
            assertEquals(listOf("labor", "parts"), rule.sourceFields)
            assertEquals(expected, rule.evaluate(spec.childFields, input, 0).proposed)
            assertEquals("7.51", rule.evaluate(spec.childFields, input + ("status" to "pending"), 0).proposed)
            assertEquals(rule, LinkedRule.parse(rule.code()).checked(spec.childFields))
            assertTrue(rule.code().contains("|=(labor + parts) / 2|"))
            assertThrows(IllegalArgumentException::class.java) {
                LinkedRule.parse(rule.code().replace("|=", "|")).checked(spec.childFields)
            }
            assertThrows(IllegalArgumentException::class.java) {
                rule.copy(source = "labor + net").checked(spec.childFields)
            }
        }
    }

    @Test fun explicitFormulaCanReplaceAnAmbiguousChoiceAndDoesNotLeakAcrossAnswers() {
        val text = book + "Use an hourly rate plus a delivery charge."
        for (model in listOf(null, PhoneModel.QWEN3)) {
            val builder = BusinessBuilder(text, model)
            val turn = requireNotNull(builder.clarification)
            for (wrong in listOf("rate + phone_number", "1 / 0", "hours / (2 - 2)", "items + status")) {
                builder.answerFormula(turn, wrong)
                assertSame(turn, builder.clarification)
                assertNotNull(builder.issue)
                assertNull(builder.draft)
                assertNull(builder.generating)
            }
            builder.answerFormula(turn, "hours × rate + delivery")
            val design = builder.draft?.design ?: requireNotNull(builder.generating)
                .review("Shop|People|Jobs|-|service|notes|FEE").design
            assertEquals("hours * rate + delivery", design.linked?.formula)
            assertEquals("23.00", design.linked?.value(mapOf("hours" to "2", "rate" to "10", "delivery" to "3")))
            builder.previous()
            val restored = requireNotNull(builder.clarification)
            builder.answerPrice(restored, BusinessPrice.FEE)
            val changed = builder.draft?.design ?: requireNotNull(builder.generating)
                .review("Shop|People|Jobs|-|service|-|ITEMS").design
            assertEquals("fee", changed.linked?.formula)
            assertFalse(changed.linked!!.childFields.any { it.name == "delivery" })
        }
    }

    @Test fun repeatedInputsRemainOneFieldAndTheOldProductFormatStaysUnchanged() {
        val tool = BusinessBuilder(book + "Formula: side * side. Give 10% off every second order.")
        val spec = requireNotNull(tool.draft?.design?.linked)
        assertEquals(14, spec.wireVersion)
        val rule = requireNotNull(spec.rule)
        assertEquals(listOf("side"), rule.sourceFields)
        assertEquals("8.10", rule.evaluate(spec.childFields, mapOf("status" to "completed", "side" to "3"), 1).proposed)
        val old = BusinessBuilder(book + "Use hours and rate. Give 10% off every other order.")
        val original = requireNotNull(old.draft?.design?.linked)
        assertEquals(11, original.wireVersion)
        assertFalse(original.rule!!.customSource)
        assertFalse("|=" in original.rule!!.code())
    }

    @Test fun arithmeticCannotOverrideOtherInstructionsOrIntroduceUnreviewedConditions() {
        for (bad in listOf("Use a flat fee. Total = hours * rate.", "Total = price. Total = rate.",
            "Total = labor + parts. When delivered, subtract 3 from the total. Create invoices when completed.",
            "Total = price. When pending, add 2 to the total.", "Total = quantity * price. When completed take 110% off total.",
            "Total = fee. When completed, add 5 to total only if VIP.",
            "Total = labor + parts. When completed set the total to 8. Only on weekends.",
            "Use formula amount + tax.", "Use formula paid + deposit.", "Use formula price + send_message.",
            "Total = amount. When completed, add 2 to total. When sold, add 1 to total.",
            "Total = fee. When completed, add 1 to the total. Email the customer.")) {
            val tool = BusinessBuilder(book + bad, PhoneModel.QWEN3)
            assertNotNull(bad, tool.issue)
            assertNull(bad, tool.generating)
            assertNull(bad, tool.draft)
        }
    }
}
