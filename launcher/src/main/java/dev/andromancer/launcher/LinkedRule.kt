package dev.andromancer.launcher

import java.math.BigDecimal
import java.math.RoundingMode

internal enum class RuleComparison(val label: String) {
    EQ("is"), NE("is not"), LT("below"), LE("at most"), GT("above"), GE("at least")
}

/** Only a typed, normalized value is compared. No expressions, scripts or SQL fragments. */
internal data class RuleCondition(val field: String, val comparison: RuleComparison, val operand: String) {
    fun checked(fields: List<RecordField>): RuleCondition {
        val target = requireNotNull(fields.singleOrNull { it.name == field }) { "Choose a field on this screen." }
        require(target.type != ArgumentType.TEXT || comparison == RuleComparison.EQ || comparison == RuleComparison.NE) {
            "Use is or is not with a text field."
        }
        return copy(operand = target.normalize(operand))
    }

    fun matches(fields: List<RecordField>, row: Record): Boolean {
        val type = fields.single { it.name == field }.type
        val raw = row.getValue(field)
        val order = when (type) {
            ArgumentType.TEXT -> raw.compareTo(operand, ignoreCase = true)
            ArgumentType.DATE -> raw.compareTo(operand) // canonical YYYY-MM-DD
            ArgumentType.DECIMAL -> raw.toBigDecimal().compareTo(operand.toBigDecimal())
            ArgumentType.POSITION -> error("Unsupported field.")
        }
        return when (comparison) {
            RuleComparison.EQ -> order == 0
            RuleComparison.NE -> order != 0
            RuleComparison.LT -> order < 0
            RuleComparison.LE -> order <= 0
            RuleComparison.GT -> order > 0
            RuleComparison.GE -> order >= 0
        }
    }

    fun description() = "${field.linkedCaption()} ${comparison.label} “$operand”"
}

internal enum class RuleEffect(val label: String) {
    DISCOUNT("Percent off"), SURCHARGE("Percent extra"), SUBTRACT("Subtract"), ADD("Add"), SET("Set to")
}

internal data class RuleResult(
    val source: String, val proposed: String, val matchNumber: Int?, val applied: Boolean,
    val retained: Boolean = false,
)

internal data class LinkedRule(
    val condition: RuleCondition, val source: String, val output: String, val effect: RuleEffect,
    val amount: String, val every: Int = 1, val customSource: Boolean = false,
) {
    val sourceFields: List<String> get() = if (customSource) formulaReferences(source)
        else source.split(" * ", limit = 3).also { inputs ->
            require(inputs.size <= 2 && inputs.all(ruleSourceField::matches) && inputs.distinct() == inputs) {
                "Choose one decimal source or multiply two different decimal fields."
            }
        }

    fun checked(fields: List<RecordField>): LinkedRule {
        require(source.isDisplayText(120)) { "Enter a formula on one line." }
        require(!customSource || needsFormula(source)) { "Use a plain field or product for this rule." }
        val inputs = if (customSource) formulaReferences(source, fields) else sourceFields
        val decimalFields = fields.filter { it.type == ArgumentType.DECIMAL }.map { it.name }
        require(output !in inputs && condition.field != output && decimalFields.containsAll(inputs + output)) {
            "Use different decimal fields for the source and result. Test a field other than the result."
        }
        require(every in 1..10_000) { "Use a frequency between 1 and 10000." }
        val canonical = RecordField("amount", ArgumentType.DECIMAL).normalize(amount)
        val value = BigDecimal(canonical)
        require(value.signum() > 0 && (effect != RuleEffect.DISCOUNT || value <= BigDecimal("100"))) {
            "Use a positive amount and a discount of at most 100%."
        }
        return copy(condition = condition.checked(fields), amount = canonical)
    }

    fun sourceAmount(fields: List<RecordField>, record: Record) = formulaAmount(source, fields, record)

    /** Evaluate a fresh proposal from the source, never from a previously discounted result. */
    fun evaluate(fields: List<RecordField>, record: Record, earlierMatches: Int): RuleResult {
        require(earlierMatches in 0 until 10_000) { "Too many previous records." }
        val original = sourceAmount(fields, record)
        val price = BigDecimal(original)
        require(price.signum() >= 0 && price < ruleAmountLimit) {
            "The source amount is outside the range for $output. Check the source fields."
        }
        val match = if (condition.matches(fields, record)) earlierMatches + 1 else null
        if (match == null || match % every != 0) return RuleResult(original, original, match, false)
        val value = BigDecimal(amount)
        val net = when (effect) {
            RuleEffect.DISCOUNT -> price - (price * value.movePointLeft(2)).setScale(2, RoundingMode.HALF_UP)
            RuleEffect.SURCHARGE -> price + price * value.movePointLeft(2)
            RuleEffect.SUBTRACT -> price - value
            RuleEffect.ADD -> price + value
            RuleEffect.SET -> value
        }.setScale(2, RoundingMode.HALF_UP)
        require(net.signum() >= 0 && net < ruleAmountLimit) {
            "The proposed value is outside the range for $output. Check the source or the rule."
        }
        return RuleResult(original, net.toPlainString(), match, true)
    }

    fun describe(): String {
        val number = BigDecimal(amount).stripTrailingZeros().toPlainString()
        val adjustment = when (effect) {
            RuleEffect.DISCOUNT -> "take $number% off $source"
            RuleEffect.SURCHARGE -> "add $number% to $source"
            RuleEffect.SUBTRACT -> "subtract $number from $source"
            RuleEffect.ADD -> "add $number to $source"
            RuleEffect.SET -> "use $number instead of $source"
        }
        val frequency = if (every == 1) "every match" else "every $every matches"
        return "${condition.description()} · $frequency. For $output, $adjustment. Otherwise use $source."
    }

    fun renamed(from: String, to: String): LinkedRule {
        fun rename(key: String) = if (key == from) to else key
        return copy(condition = condition.copy(field = rename(condition.field)),
            source = source.replace(ruleSourceField) { rename(it.value) }, output = rename(output))
    }

    // Only the final text operand may contain a separator. Field identifiers and numbers are validated separately.
    fun code() = listOf(condition.field, condition.comparison.name, if (customSource) "=$source" else source,
        output, effect.name, amount, every, condition.operand)
        .joinToString("|")

    companion object {
        private fun needsFormula(source: String) = !legacyRuleSource.matches(source) ||
            '*' in source && source.substringBefore(" * ") == source.substringAfter(" * ")

        // Older rule packets accept only a field or a canonical two-field product.
        // A formula is opt-in and has a distinct wire marker and definition version.
        fun forSource(
            condition: RuleCondition, source: String, output: String, effect: RuleEffect,
            amount: String, every: Int,
        ) = LinkedRule(condition, source, output, effect, amount, every, needsFormula(source))

        fun parse(code: String): LinkedRule {
            val parts = code.split('|', limit = 8)
            require(parts.size == 8) { "Invalid business rule." }
            return LinkedRule(RuleCondition(parts[0], RuleComparison.valueOf(parts[1]), parts[7]),
                parts[2].removePrefix("="), parts[3], RuleEffect.valueOf(parts[4]), parts[5], parts[6].toInt(),
                parts[2].startsWith("=")).also {
                require(it.code() == code) { "Invalid business rule." }
            }
        }
    }
}

private val ruleSourceField = Regex("[a-z][a-z0-9_]{0,23}")
private val legacyRuleSource = Regex("""[a-z][a-z0-9_]{0,23}(?: \* [a-z][a-z0-9_]{0,23})?""")
private val ruleAmountLimit = BigDecimal("1000000000")

internal fun LinkedSpec.ruleAt(level: LinkedLevel): LinkedRule? = when (level) {
    LinkedLevel.PARENTS -> null
    LinkedLevel.CHILDREN -> rule
    LinkedLevel.DETAILS -> details?.rule
}

internal fun LinkedSpec.withRule(level: LinkedLevel, next: LinkedRule?): LinkedSpec = when (level) {
    LinkedLevel.PARENTS -> throw IllegalArgumentException("Choose a screen with an owner.")
    LinkedLevel.CHILDREN -> copy(rule = next)
    LinkedLevel.DETAILS -> copy(details = requireNotNull(details) { "Add a third screen first." }.copy(rule = next))
}

internal val LinkedSpec.hasRule get() = rule != null || details?.rule != null
