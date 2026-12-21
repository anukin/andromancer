package dev.andromancer.launcher

private const val RULE_HINT = "Try “For Visits when status is completed take 10% off fee into net every 5 matches”."
private const val ruleKey = "[a-z][a-z0-9_]{0,23}"
private const val ruleNumber = "[0-9]{1,9}(?:[.][0-9]{1,2})?"
private val clause = Regex(
    """($ruleKey) (is not|is|at least|at most|above|below) ("[^"]{1,120}"|[a-z0-9_.-]{1,120}) (.+)""",
    RegexOption.IGNORE_CASE,
)
private val adjustment = Regex(
    """(take|subtract|add|set) ($ruleNumber)(%?) (off|from|to|instead of) ([a-z0-9_().+*/ -]{1,120}) into ($ruleKey)(?: every ([1-9][0-9]{0,4}) matches)?""",
    RegexOption.IGNORE_CASE,
)

/** Exactly one, fully scoped change. Free text with spaces must be quoted. */
internal fun LinkedSpec.ruleRequest(command: String): LinkedEdit.Rule? {
    val remove = "Remove rule for "
    if (command.startsWith(remove, true)) {
        val level = screenLevels().drop(1).singleOrNull { command.drop(remove.length).equals(it.second, true) }?.first
        require(level != null && ruleAt(level) != null) { "Select a screen with a rule to remove." }
        return LinkedEdit.Rule(level, null)
    }
    if (!command.startsWith("For ", true)) return null
    val (level, screen) = requireNotNull(screenLevels().drop(1).singleOrNull {
        command.startsWith("For ${it.second} when ", true)
    }) { RULE_HINT }
    val (field, comparison, operand, action) = requireNotNull(
        clause.matchEntire(command.drop("For $screen when ".length)),
    ) { RULE_HINT }.destructured
    val (verb, amount, percent, preposition, source, output, every) = requireNotNull(
        adjustment.matchEntire(action),
    ) { RULE_HINT }.destructured
    val effect = ruleEffect(verb, percent, preposition)
    val condition = RuleCondition(field.lowercase(), RuleComparison.entries.single { it.label.equals(comparison, true) },
        operand.removeSurrounding("\""))
    val fields = fieldsAt(level)
    val rule = LinkedRule.forSource(condition, normalizeTotal(source, fields), output.lowercase(), effect, amount, every.toIntOrNull() ?: 1)
    return LinkedEdit.Rule(level, rule.checked(fields))
}

internal fun ruleEffect(verb: String, percent: String, preposition: String) =
    when ("$verb$percent $preposition".lowercase()) {
        "take% off" -> RuleEffect.DISCOUNT
        "add% to" -> RuleEffect.SURCHARGE
        "add to" -> RuleEffect.ADD
        "subtract from" -> RuleEffect.SUBTRACT
        "set instead of" -> RuleEffect.SET
        else -> throw IllegalArgumentException(RULE_HINT)
    }
