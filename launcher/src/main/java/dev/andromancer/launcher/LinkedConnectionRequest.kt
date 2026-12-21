package dev.andromancer.launcher

private val labelPattern = """[\p{L}][\p{L}\p{M}\p{N} '-]{0,31}"""
private val ambiguous = Regex("""\b(?:and|then|also|or|delete|send|share|call|pay|run|execute|upload|export|open)\b""",
    RegexOption.IGNORE_CASE)

/** Only ever binds names against the current screens. Resolving row IDs needs a separate, local review. */
internal fun LinkedSpec.connectionRequest(command: String): LinkedEdit? {
    val change = when {
        command.equals("Remove link for $children", true) -> LinkedEdit.Reference(null)
        command.equals("Remove cross-screen total", true) -> LinkedEdit.Rollup(null)
        command.startsWith("Link ", true) -> {
            val prefix = "Link $children to $parents as "
            require(command.startsWith(prefix, true)) { "Try “${prefix}Referred by”." }
            val label = command.drop(prefix.length)
            require(Regex(labelPattern).matches(label) && !ambiguous.containsMatchIn(label)) {
                "Choose a short link label and make one change at a time."
            }
            LinkedEdit.Reference(label)
        }
        command.startsWith("Calculate ", true) -> {
            // Both fields must be fully qualified, even if their names happen to be unique.
            val terms = screenLevels().flatMap { (level, screen) ->
                fieldsAt(level).filter { it.type == ArgumentType.DECIMAL }
                    .map { ("$screen.${it.name}") to LinkedTerm(level, it.name) }
            }
            val hint = "Try “Calculate Uninvoiced as Visits.net minus Invoices.amount”."
            val name = requireNotNull(Regex("Calculate ($labelPattern) as (.+)", RegexOption.IGNORE_CASE)
                .matchEntire(command)) { hint }
            val expression = name.groupValues[2]
            val (left, right, subtract) = requireNotNull(terms.flatMap { (a, left) ->
                terms.mapNotNull { (b, right) ->
                    when {
                        expression.equals("$a minus $b", true) -> Triple(left, right, true)
                        expression.equals("$a plus $b", true) -> Triple(left, right, false)
                        else -> null
                    }
                }
            }.singleOrNull()) { hint }
            require(!ambiguous.containsMatchIn(name.groupValues[1])) { hint }
            LinkedEdit.Rollup(LinkedRollup(name.groupValues[1], left, right, subtract))
        }
        else -> return null
    }
    linkedDefinition("Linked design", this).editedLinkedDesign(change)
    return change
}
