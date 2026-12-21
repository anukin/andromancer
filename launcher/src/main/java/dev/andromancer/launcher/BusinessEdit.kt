package dev.andromancer.launcher

private val discountEdit = Regex("""(?:change|set|update|make) (?:the |my )?discount (?:to )?(\d{1,3}(?:\.\d{1,2})?)\s*(?:%|percent)""",
    RegexOption.IGNORE_CASE)
private val chartEdit = Regex("""(?:show(?: me)?|add (?:a )?(?:chart (?:of|for)|graph of)|plot) ((?:daily |weekly |monthly )?(?:(?:net |average |completed )?(?:revenue|earnings|sales|fees?|costs?|totals|amounts|entries|orders|appointments|visits|invoices|counts?|appointment counts))(?: (?:by|per) [a-z]+)?)""",
    RegexOption.IGNORE_CASE)

/** Existing totals, fields and rule conditions stay authoritative in edit requests. */
internal fun LinkedSpec.businessEdit(command: String): LinkedEdit? {
    val edit = discountEdit.matchEntire(command)?.let { match ->
        val candidates = screenLevels().drop(1).mapNotNull { (level, _) ->
            ruleAt(level)?.takeIf { it.effect == RuleEffect.DISCOUNT }?.let { level to it }
        }
        val (level, old) = requireNotNull(candidates.singleOrNull()) {
            "Choose a specific screen in Business rule to set the discount."
        }
        LinkedEdit.Rule(level, old.copy(amount = match.groupValues[1]).checked(fieldsAt(level)))
    } ?: chartEdit.matchEntire(command)?.let { match ->
        val condition = rule?.condition ?: automation?.condition
        val trigger = if (condition == null) "completed" else {
            require(condition.field == "status" && condition.comparison == RuleComparison.EQ) {
                "Use the dashboard editor to choose the status filter."
            }
            condition.operand
        }
        val brief = BusinessBrief("Show " + match.groupValues[1], policy = BusinessPolicy(trigger = trigger))
        val proposal = brief.withAnalytics(copy(charts = emptyList()))
        val chart = requireNotNull(proposal.charts.singleOrNull()) { "Describe one chart, such as weekly earnings." }
        LinkedEdit.Chart(charts.size, chart)
    } ?: return null
    linkedDefinition("Business", this).editedLinkedDesign(edit)
    return edit
}
