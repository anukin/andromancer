package dev.andromancer.launcher

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

private const val FORMULA_HINT = "Use a short formula with decimal child fields, numbers, +, -, *, / and parentheses."
private val divisionContext = MathContext(24, RoundingMode.HALF_UP)
private val maxMagnitude = BigDecimal("1000000000000000000000000000000") // 10^30
private val maxResult = BigDecimal("1000000000000000000") // 10^18

internal fun LinkedSpec.validateFormula() {
    val expression = formula ?: return
    formulaReferences(expression, childFields)
}

/** Without a schema, collect input names for an owner-provided formula. The same parser
 * checks the names and operators again against the final, typed screen before saving. */
internal fun formulaReferences(expression: String, fields: List<RecordField>? = null): List<String> {
    val parser = FormulaParser(expression, fields, null)
    parser.evaluate()
    require(parser.variables.isNotEmpty()) { "A linked formula must reference at least one decimal child field." }
    return parser.variables.toList()
}

/** Returns null for an absent formula; otherwise returns a canonical amount rounded HALF_UP to cents. */
internal fun LinkedSpec.value(row: Record): String? {
    val expression = formula ?: return null
    return formulaAmount(expression, childFields, row)
}

internal fun formulaAmount(expression: String, fields: List<RecordField>, row: Record): String {
    val parser = FormulaParser(expression, fields, row)
    val result = requireNotNull(parser.evaluate())
    require(parser.variables.isNotEmpty()) { "A linked formula must reference at least one decimal child field." }
    require(result.abs() < maxResult) { "The linked formula result is too large." }
    return result.setScale(2, RoundingMode.HALF_UP).toPlainString()
}

/** Grammar: expression := term ((+|-) term)*; term := atom ((*|/) atom)*; atom := number|field|(expression). */
private val inputKey = Regex("[a-z][a-z0-9_]{0,23}")

private class FormulaParser(
    private val input: String,
    private val fields: List<RecordField>?,
    private val row: Record?,
) {
    private var index = 0
    private var operators = 0
    private var depth = 0
    val variables = linkedSetOf<String>()

    init { require(input.length in 1..120) { FORMULA_HINT } }

    // A null intermediate depends on a future row. Constants can still be validated now.
    fun evaluate(): BigDecimal? {
        val value = expression()
        whitespace()
        require(index == input.length) { FORMULA_HINT }
        bounded(value)
        return value
    }

    private fun expression(): BigDecimal? {
        var result = term()
        while (true) {
            whitespace()
            val operator = peek()
            if (operator != '+' && operator != '-') return result
            advanceOperator()
            val right = term()
            result = when {
                result == null || right == null -> null
                operator == '+' -> result.add(right)
                else -> result.subtract(right)
            }
            bounded(result)
        }
    }

    private fun term(): BigDecimal? {
        var result = atom()
        while (true) {
            whitespace()
            val operator = peek()
            if (operator != '*' && operator != '/') return result
            advanceOperator()
            val right = atom()
            if (operator == '/' && right != null) {
                require(right.signum() != 0) { "Cannot divide by zero in this linked formula." }
            }
            result = when {
                result == null || right == null -> null
                operator == '/' -> result.divide(right, divisionContext)
                else -> result.multiply(right)
            }
            bounded(result)
        }
    }

    private fun atom(): BigDecimal? {
        whitespace()
        return when {
            peek() == '(' -> {
                depth++
                require(depth <= 6) { "Use no more than 6 nested parentheses." }
                index++
                val value = expression()
                whitespace()
                require(peek() == ')') { FORMULA_HINT }
                index++
                depth--
                value
            }
            peek()?.isDigit() == true -> number()
            peek()?.isLetter() == true || peek() == '_' -> field()
            else -> throw IllegalArgumentException(FORMULA_HINT)
        }
    }

    private fun number(): BigDecimal {
        val start = index
        while (peek()?.isDigit() == true) index++
        if (peek() == '.') {
            index++
            val fraction = index
            while (peek()?.isDigit() == true) index++
            require(index > fraction) { FORMULA_HINT }
        }
        val token = input.substring(start, index)
        val pieces = token.split('.')
        require(pieces[0].length <= 9 && (pieces.getOrNull(1)?.length ?: 0) <= 2) { "Formula numbers may have up to 9 digits and 2 decimal places." }
        return BigDecimal(token)
    }

    private fun field(): BigDecimal? {
        val start = index++
        while (peek()?.let { it.isLetterOrDigit() || it == '_' } == true) index++
        val name = input.substring(start, index)
        if (fields == null) {
            require(row == null && inputKey.matches(name)) { "Use a field name of up to 24 letters, numbers or underscores." }
            variables += name
            return null
        }
        val spec = fields.singleOrNull { it.name == name }
        require(spec != null && spec.type == ArgumentType.DECIMAL) { "Formula field '$name' must be a decimal child field." }
        variables += name
        val values = row ?: return null
        val raw = requireNotNull(values[name]) { "Formula field '$name' is missing from the linked row." }
        return BigDecimal(spec.normalize(raw))
    }

    private fun advanceOperator() {
        operators++
        require(operators <= 24) { "Use no more than 24 formula operators." }
        index++
    }

    private fun bounded(value: BigDecimal?) {
        if (value == null) return
        require(value.abs() < maxMagnitude && value.precision() <= 64 && value.scale() in -24..48) {
            "The linked formula exceeds its safe numeric range."
        }
    }

    private fun whitespace() { while (peek()?.isWhitespace() == true) index++ }
    private fun peek() = input.getOrNull(index)
}
