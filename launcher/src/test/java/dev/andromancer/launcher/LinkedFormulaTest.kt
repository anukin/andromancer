package dev.andromancer.launcher

import org.junit.Assert.*
import org.junit.Test

class LinkedFormulaTest {
    private val fields = listOf(
        RecordField("quantity", ArgumentType.DECIMAL),
        RecordField("price", ArgumentType.DECIMAL),
        RecordField("tax", ArgumentType.DECIMAL),
        RecordField("label", ArgumentType.TEXT),
    )
    private fun spec(formula: String?) = LinkedSpec("Stock", listOf(RecordField("name", ArgumentType.TEXT)),
        "Orders", fields, formula)
    private val row = mapOf("quantity" to "2.50", "price" to "4.00", "tax" to "0.50", "label" to "Synthetic")

    @Test fun respectsPrecedenceParenthesesAndCanonicalRounding() {
        val total = spec("quantity * price + tax")
        total.validateFormula()
        assertEquals("10.50", total.value(row))
        assertEquals("13.00", spec("(quantity + price) * 2").value(row))
        assertEquals("15.00", spec("(quantity + price) * 2").value(row + ("price" to "5")))
        assertEquals("2.50", spec("price / 1.6").value(row))
        assertEquals("6.25", spec("price / 1.6").value(row + ("price" to "10")))
        assertEquals("0.33", spec("price / 3").value(mapOf("quantity" to "2", "price" to "1.00", "tax" to "0", "label" to "x")))
        assertEquals("-2.00", spec("tax - quantity").value(row))
        assertEquals("-1.50", spec("tax - quantity").value(row + ("tax" to "1")))
        assertEquals("0.51", spec("price / 2").value(mapOf("quantity" to "2", "price" to "1.01", "tax" to "0", "label" to "x")))
    }

    @Test fun nullFormulaReturnsNullAndValidationRequiresAChildVariable() {
        assertNull(spec(null).value(row))
        assertThrows(IllegalArgumentException::class.java) { spec("12 + 4").validateFormula() }
        assertThrows(IllegalArgumentException::class.java) { spec("price + label").validateFormula() }
        assertThrows(IllegalArgumentException::class.java) { spec("missing + price").validateFormula() }
    }

    @Test fun boundsFormulaLengthNestingOperatorsAndNumericMagnitude() {
        assertThrows(IllegalArgumentException::class.java) { spec("price" + "+1".repeat(60)).validateFormula() }
        assertThrows(IllegalArgumentException::class.java) { spec("(".repeat(7) + "price" + ")".repeat(7)).validateFormula() }
        assertThrows(IllegalArgumentException::class.java) { spec("price" + "+1".repeat(25)).validateFormula() }
        assertThrows(IllegalArgumentException::class.java) { spec("price * 999999999 * 999999999 * 999999999 * 999999999").value(row) }
        assertThrows(IllegalArgumentException::class.java) { spec("price * 999999999999999999999").validateFormula() }
    }

    @Test fun rejectsCodeUnaryUnknownNonDecimalAndMalformedSyntax() {
        val invalid = listOf(
            "-price", "+price", "price ** 2", "price // 2", "price / 0", "price / (quantity-quantity)",
            "sum(price)", "price; DROP TABLE records", "price + system.exit(0)", "price + label",
            "price + unknown", "price +", "(price + quantity", "price + quantity)",
            "price + 1e6", "price + 1.", "price + .5", "quantity / 0",
        )
        for (formula in invalid) assertThrows(formula, IllegalArgumentException::class.java) {
            spec(formula).value(row)
        }
    }

    @Test fun divisionByZeroIsCheckedAgainstActualRowsAndRoundingIsBounded() {
        val formula = spec("price / (quantity - 2.5)")
        formula.validateFormula()
        assertThrows(IllegalArgumentException::class.java) { formula.value(row) }
        val large = spec("price * quantity * 2")
        assertThrows(IllegalArgumentException::class.java) {
            large.value(mapOf("quantity" to "999999999", "price" to "999999999", "tax" to "0", "label" to "x"))
        }
    }

    @Test fun knownZeroDivisorsAreInvalidEvenBeforeTheFirstEntry() {
        for (source in listOf("price / 0", "quantity / (1 - 1)", "(quantity / price) / (2 * 0)")) {
            assertThrows(source, IllegalArgumentException::class.java) { spec(source).validateFormula() }
        }
        val dependent = spec("price / (quantity - 1)")
        dependent.validateFormula()
        assertEquals("2.67", dependent.value(row))
        assertThrows(IllegalArgumentException::class.java) { dependent.value(row + ("quantity" to "1")) }
    }
}
