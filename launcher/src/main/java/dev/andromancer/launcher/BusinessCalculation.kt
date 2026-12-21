package dev.andromancer.launcher

/** User-owned arithmetic. No executable text or saved values are passed to the model. */
@ConsistentCopyVisibility
internal data class BusinessCalculation private constructor(val expression: String, val fields: List<String>) {
    companion object {
        fun parse(input: String): BusinessCalculation {
            val source = input.trim()
            require(source.isDisplayText(120)) { FORMULA_EXAMPLE }
            val expression = normalizeTotal(source)
            val names = formulaReferences(expression)
            require(names.size in 1..3) { "Use one to three numeric inputs for the total." }
            require(names.all(::businessNumber)) {
                "Use short numeric field names. Leave out contact details, actions and fields already supplied by the app."
            }
            return BusinessCalculation(expression, names)
        }
    }
}

internal data class BusinessAdjustment(
    val trigger: String, val effect: RuleEffect, val amount: String, val every: Int,
)

internal data class BusinessTerms(
    val description: String, val calculation: BusinessCalculation?, val adjustment: BusinessAdjustment?,
)

private const val FORMULA_EXAMPLE = "Give the formula its own sentence. Try “Total = hours * rate + materials.”"
private const val ADJUSTMENT_EXAMPLE = "Use one rule in its own sentence. Try “When completed, add 5% to the total every 3 matches.”"
private val formulaClause = Regex(
    """(?:(?:use (?:the )?)?formula(?: is|[ :]?=|:)? +|(?:calculate|compute|set) (?:the )?total (?:as|to|using) +|(?:the )?(?:total|amount) *(?:=|:) *|(?:the )?total is +)(.+)""",
    RegexOption.IGNORE_CASE,
)
private val formulaCue = Regex("""\bformula\b|(?:total|amount) *(?:=|:)|\b(?:calculate|compute|set) (?:the )?total (?:as|to|using)\b|\btotal is\b.*(?:[+*/×÷−-]|\b(?:plus|minus|divided by)\b)""")
private const val VALUE = "([0-9]{1,9}(?:[.][0-9]{1,2})?)"
private val adjustmentClause = Regex(
    """when ([a-z]+),? (add|subtract|take) $VALUE(%)? (to|from|off) (?:the )?(?:total|amount)(?: every ([1-9][0-9]{0,4}) matches)?""",
)
private val replaceTotal = Regex("""when ([a-z]+),? set (?:the )?(?:total|amount) to $VALUE(?: every ([1-9][0-9]{0,4}) matches)?""")
private val adjustmentCue = Regex(
    """\bwhen\b.*\b(?:take|subtract|add|set|apply)\b.*\b(?:total|amount)\b|\b(?:add|take|subtract) [0-9.]+%? (?:to|from|off) (?:the )?(?:amount|total)\b|\b(?:when|if|once)\b.*\b(?:add|subtract|apply) [0-9]""",
)

private fun readAdjustment(clause: String): BusinessAdjustment {
    val fixed = replaceTotal.matchEntire(clause)
    val adjustment = if (fixed != null) {
        val (event, value, count) = fixed.destructured
        BusinessAdjustment(event, RuleEffect.SET, value, count.toIntOrNull() ?: 1)
    } else {
        val (event, verb, value, percent, preposition, count) =
            requireNotNull(adjustmentClause.matchEntire(clause)) { ADJUSTMENT_EXAMPLE }.destructured
        BusinessAdjustment(event, ruleEffect(verb, percent, preposition), value, count.toIntOrNull() ?: 1)
    }
    val (status, effect, amount, every) = adjustment
    require(businessEvent.matches(status) && every in 1..10_000) { ADJUSTMENT_EXAMPLE }
    require(amount.toBigDecimal().signum() > 0 && (effect != RuleEffect.DISCOUNT || amount.toBigDecimal() <= 100.toBigDecimal())) {
        "Use a positive adjustment and a discount of at most 100%."
    }
    return adjustment
}

/** Keep full clauses separate. A partial formula or rule must never turn into ordinary pricing. */
internal fun splitBusinessTerms(message: String): BusinessTerms {
    val sentences = mutableListOf<String>()
    var calculation: BusinessCalculation? = null
    var adjustment: BusinessAdjustment? = null
    for (part in message.split(Regex("""(?<=[.!?;]) +"""))) {
        val clause = part.removeSuffix(".").removeSuffix(";").lowercase()
        val formula = formulaClause.matchEntire(clause)
        when {
            formula != null -> {
                require(calculation == null) { "Use one formula for the entry total." }
                calculation = BusinessCalculation.parse(formula.groupValues[1])
            }
            adjustmentCue.containsMatchIn(clause) -> {
                require(adjustment == null) { "Use one adjustment per entry." }
                adjustment = readAdjustment(clause)
            }
            else -> {
                require(!formulaCue.containsMatchIn(clause)) { FORMULA_EXAMPLE }
                sentences += part
            }
        }
    }
    require(sentences.isNotEmpty()) { "Describe the app and its screens before the formula." }
    return BusinessTerms(sentences.joinToString(" "), calculation, adjustment)
}

internal fun BusinessCalculation.checkCapacity(policy: BusinessPolicy) {
    require(!policy.hasRule || fields.size <= 2) {
        "Use up to two inputs with a rule. The adjusted amount needs a separate field."
    }
}
