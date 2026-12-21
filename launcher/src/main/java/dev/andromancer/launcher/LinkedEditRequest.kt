package dev.andromancer.launcher

private const val EDIT_HINT = "Enter one change: add a field, rename a field, change the total, or remove the total."
private const val FIELD_HINT = "Use a field name of up to 24 letters, numbers, spaces, or underscores, starting with a letter."
private val fieldKey = Regex("[a-z][a-z0-9_]{0,23}")
private val spaces = Regex(" +")
private val ambiguousField = Regex("""\b(?:and|or|then|also)\b""")
private val plainDefault = Regex("""[\p{L}\p{M}\p{N} '_’/+@-]+""")
private val compoundDefault = Regex(
    """\b(?:and|or|then|also|afterwards|add|apply|change|delete|execute|export|open|remove|rename|run|send|sync|upload|with default)\b""",
    RegexOption.IGNORE_CASE,
)
private val changeTotal = Regex("""change (?:the )?total to (.+)""", RegexOption.IGNORE_CASE)
private val removeTotal = Regex("""remove (?:the )?total""", RegexOption.IGNORE_CASE)
private val wordOperator = Regex("""(?<=[a-z0-9_)]) +(?:multiplied by|divided by|times|plus|minus) +(?=[a-z0-9_(])""")
private val symbolOperator = Regex(""" *([+*/-]) *""")

internal fun LinkedSpec.screenLevels() = listOfNotNull(
    LinkedLevel.PARENTS to parents, LinkedLevel.CHILDREN to children, details?.let { LinkedLevel.DETAILS to it.label },
)

private fun LinkedSpec.formulaChange(command: String): LinkedEdit.Formula {
    val matches = screenLevels().drop(1).mapNotNull { (level, name) ->
        val label = Regex.escape(name)
        val scoped = Regex("""(change|remove) (?:the )?total for $label( to .+)?""", RegexOption.IGNORE_CASE)
            .matchEntire(command)
        if (scoped == null) return@mapNotNull null
        level to (scoped.groupValues[1] + " total" + scoped.groupValues[2])
    }
    val (level, operation) = if (matches.isEmpty() && details == null) LinkedLevel.CHILDREN to command
    else requireNotNull(matches.singleOrNull()) {
        if (details == null) EDIT_HINT else "Name either $children or ${details.label} after ‘total for’."
    }
    val pair = if (level == LinkedLevel.DETAILS) detailSpec() else this
    if (removeTotal.matches(operation)) {
        require(pair.formula != null) { "This screen already has no total." }
        return LinkedEdit.Formula(null, level)
    }
    val match = changeTotal.matchEntire(operation) ?: throw IllegalArgumentException(EDIT_HINT)
    return LinkedEdit.Formula(pair.requestedTotal(match.groupValues[1]), level)
}

/** Resolves a single typed edit against the visible schema. The store still reviews the affected rows. */
internal fun linkedEditRequest(spec: LinkedSpec, text: String): LinkedEdit {
    val command = text.trim(' ')
    require(command.isDisplayText(512)) { "Enter one change on a single line, up to 512 characters." }
    spec.layoutRequest(command)?.let {
        linkedDefinition("Linked design", spec).editedLinkedDesign(it)
        return it
    }
    spec.relatedRequest(command)?.let { return it }
    linkedAttachment(spec, command)?.let { return it }
    spec.ruleRequest(command)?.let { return it }
    spec.connectionRequest(command)?.let { return it }
    spec.chartRequest(command)?.let { return it }
    spec.automationRequest(command)?.let { return it }
    val edit = when {
        command.startsWith("add ", ignoreCase = true) -> spec.addRequest(command)
        command.startsWith("rename ", ignoreCase = true) -> spec.renameRequest(command)
        else -> spec.formulaChange(command)
    }
    linkedDefinition("Linked design", spec).editedLinkedDesign(edit)
    return edit
}

private fun LinkedSpec.addRequest(command: String): LinkedEdit.Add {
    val (level, match) = matchScreen(command,
        "Enter 'Add text field phone to $parents with default Unknown'. Use the exact screen name.",
    ) { screen -> """add +(?:(?:a|an) +)?([a-z]+) +field +(?:called +)?(.+?) +to +$screen +with +default +(.+)""" }
    val (type, name, default) = match.destructured
    val field = RecordField(newFieldKey(name), when (type.lowercase()) {
        "text" -> ArgumentType.TEXT
        "decimal" -> ArgumentType.DECIMAL
        "date" -> ArgumentType.DATE
        else -> throw IllegalArgumentException("Choose text, decimal, or date for the new field.")
    })
    val value = if (field.type == ArgumentType.TEXT) textDefault(default) else default.trim(' ')
    field.normalize(value)
    return LinkedEdit.Add(level, field, value)
}

private fun LinkedSpec.renameRequest(command: String): LinkedEdit.Rename {
    val (level, match) = matchScreen(command,
        "Enter 'Rename current field to new field in $children'. Use the exact screen name.",
    ) { screen -> """rename +(.+?) +in +$screen""" }
    val candidates = fieldsAt(level).mapNotNull { field ->
        val rename = Regex("""${fieldNamePattern(field.name)} +to +(.+)""", RegexOption.IGNORE_CASE)
            .matchEntire(match.groupValues[1]) ?: return@mapNotNull null
        field.name to rename.groupValues[1]
    }
    require(candidates.size == 1) { "Use the exact current field name. Keep underscores if it contains 'to'." }
    val (from, to) = candidates.single()
    return LinkedEdit.Rename(level, from, newFieldKey(to))
}

private fun LinkedSpec.matchScreen(
    command: String, hint: String, pattern: (String) -> String,
): Pair<LinkedLevel, MatchResult> = screenLevels()
    .mapNotNull { (level, name) ->
        Regex(pattern(Regex.escape(name)), RegexOption.IGNORE_CASE).matchEntire(command)?.let { level to it }
    }.singleOrNull() ?: throw IllegalArgumentException(hint)

private fun fieldNamePattern(name: String) =
    "(?:${Regex.escape(name)}|${Regex.escape(name.replace('_', ' '))})"

private fun newFieldKey(name: String): String {
    val lower = name.trim(' ').lowercase()
    val key = lower.replace(spaces, "_")
    require(fieldKey.matches(key)) { FIELD_HINT }
    require(!ambiguousField.containsMatchIn(lower)) { "Enter one field name. Use underscores for names containing 'and' or 'or'." }
    return key
}

private fun textDefault(raw: String): String {
    val value = raw.trim(' ')
    if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
        val literal = value.substring(1, value.lastIndex)
        require('"' !in literal) { "Use one quoted default value." }
        return literal.trim(' ')
    }
    require(plainDefault.matches(value) && !compoundDefault.containsMatchIn(value)) {
        "Enter one default value. Put text with punctuation or words such as 'and' in double quotes."
    }
    return value
}

internal fun normalizeTotal(source: String, fields: List<RecordField> = emptyList()): String {
    var expression = source.lowercase().replace('×', '*').replace('÷', '/').replace('−', '-')
    for (field in fields.sortedByDescending { it.name.length }) {
        if ('_' in field.name) {
            expression = expression.replace(Regex("""\b${fieldNamePattern(field.name)}\b"""), field.name)
        }
    }
    expression = expression.replace(wordOperator) { operator ->
        when (operator.value.trim()) {
            "times", "multiplied by" -> " * "
            "divided by" -> " / "
            "plus" -> " + "
            else -> " - "
        }
    }.replace(symbolOperator, " $1 ").trim()
    return expression
}

private fun LinkedSpec.requestedTotal(source: String): String {
    val expression = normalizeTotal(source, childFields)
    require(formula?.replace(" ", "") != expression.replace(" ", "")) { "Enter a different total formula." }
    return expression
}
