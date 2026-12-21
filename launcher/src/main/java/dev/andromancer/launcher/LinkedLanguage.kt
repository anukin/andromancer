package dev.andromancer.launcher

private const val LINKED_HINT = "Describe one parent and one child screen, their fields, and an optional per-parent total."
private val spaces = Regex("\\s+")
private val createStart = Regex(
    """^(?:(?:can|could|would) you )?(?:please,? )?(?:make|build|create|design|generate) (?:me )?(?:an? )?(linked )?app\b"""
)
private val sectionHint = Regex("""\. [a-z][a-z0-9 -]{0,31} have """)
private val linkedCue = Regex("""\b(?:(?:parent|child) (?:screens?|fields?)|belongs to)\b""")
private val namedEntityPair = Regex("""\bapp (?:called|named) .{1,48}? with [a-z][a-z0-9 -]{0,31} and [a-z][a-z0-9 -]{0,31}\. [a-z]""")
private val pluralScreens = Regex("""\bapp (?:called|named) .{1,48}? with [a-z][a-z0-9 -]{0,30}s and [a-z][a-z0-9 -]{0,30}s[.!?]?$""")
private val genericFieldPair = Regex("""\bwith [^.]{1,64} and [^.]{1,64} fields?\b""")
private val safeComposite = Regex("""\b(?:send|sync|online|automatically|every time|notify|share|delete|then|also)\b|\bemail (?:it|them|to|the)\b""", RegexOption.IGNORE_CASE)
private val appHead = Regex("""^(?:(?:called|named) )?(.{1,48}?) with (.{1,32}?) and (.{1,32}?)$""")
private val section = Regex("""^(.{1,32}?) have (.{1,180}?)$""", RegexOption.IGNORE_CASE)
private val total = Regex("""^(?:total|sum) (.{1,60}?) per (.{1,32}?)$""", RegexOption.IGNORE_CASE)
private val explicitField = Regex("""^([a-z][a-z0-9_]{0,23}):(text|decimal|date)$""", RegexOption.IGNORE_CASE)
private val identifier = Regex("""\b(?:id|code|[a-z0-9]+ number)$""")
private val inferredNumber = Regex("""\b(?:quantity|quantities|price|prices|amount|charge|charges|fee|fees|cost|costs|rate|rates|hours|hour|decimal|number|units|weight|tax|balance|salary|score|distance|duration)\b|^net$""", RegexOption.IGNORE_CASE)
private val inferredDate = Regex("""\b(?:date|day|deadline|due|start|end|created|updated|birthday|month)\b""", RegexOption.IGNORE_CASE)
private val words = Regex("""[\p{L}][\p{L}\p{N}'’-]*""")
private val fieldText = Regex("""[\p{L}\p{N}_'’ -]+""")

// A list such as “hours, fees and notes” describes fields despite the plural endings.
internal fun isLikelyLinkedField(name: String) = name in setOf("name", "notes", "text", "phone", "email") ||
    identifier.containsMatchIn(name) || inferredDate.containsMatchIn(name) || inferredNumber.containsMatchIn(name)

private fun linkedText(input: String) = input.trim().lowercase().replace('’', '\'').replace(spaces, " ")

internal fun isLinkedRequest(input: String): Boolean {
    // Only creation requests can claim a design. A saved app or list item may itself be called Linked App.
    val text = linkedText(input)
    val head = createStart.find(text) ?: return false
    return head.groupValues[1].isNotEmpty() || sectionHint.findAll(text).take(2).count() == 2 ||
        linkedCue.containsMatchIn(text) ||
        (namedEntityPair.containsMatchIn(text) || pluralScreens.containsMatchIn(text)) && !genericFieldPair.containsMatchIn(text)
}

/** Returns null only when the input is not a linked-app request. Plausible linked requests fail closed. */
internal fun linkedRequest(input: String): Definition? {
    if (!isLinkedRequest(input)) return null
    require(input.trim().isDisplayText(512)) { LINKED_HINT }
    val text = linkedText(input).replaceFirst(createStart, "").trimStart()
    require(!safeComposite.containsMatchIn(text)) { "Linked apps support one local relationship and calculation at a time." }
    val sentences = text.split(Regex("\\.(?=\\s+[a-z])")).map { it.trim().trimEnd('.') }
        .filter { it.isNotEmpty() }
    require(sentences.size in 3..4) { LINKED_HINT }
    val head = appHead.matchEntire(sentences[0])
        ?: throw IllegalArgumentException(LINKED_HINT)
    val title = titleCase(head.groupValues[1].trim())
    val parent = label(head.groupValues[2])
    val child = label(head.groupValues[3])
    require(!parent.equals(child, ignoreCase = true)) { "Choose two different screen names." }

    val parentFields = fields(sentences[1], parent)
    val childFields = fields(sentences[2], child)
    var formula: String? = null
    if (sentences.size == 4) {
        val match = total.matchEntire(sentences[3]) ?: throw IllegalArgumentException(LINKED_HINT)
        val scope = label(match.groupValues[2])
        require(linkedEntity(scope) == linkedEntity(parent)) {
            "The calculation scope must name the parent screen."
        }
        formula = formula(match.groupValues[1], childFields)
    }
    return linkedDefinition(title, LinkedSpec(parent, parentFields, child, childFields, formula))
}

private fun fields(sentence: String, expectedLabel: String): List<RecordField> {
    val match = section.matchEntire(sentence) ?: throw IllegalArgumentException(LINKED_HINT)
    val actual = label(match.groupValues[1])
    require(actual.equals(expectedLabel, ignoreCase = true)) { "Describe each screen’s fields under its own name." }
    val entries = match.groupValues[2].split(Regex(" *, *| +and +| +or +"))
    require(entries.size in 1..6 && entries.none(String::isBlank)) { "Use one to six unambiguous fields per screen." }
    val explicitlyTyped = entries.map { explicitField.matchEntire(it) != null }
    require(explicitlyTyped.none { it } || explicitlyTyped.all { it }) {
        "Type every field explicitly, or omit types for inference."
    }
    val parsed = entries.map { entry ->
        val explicit = explicitField.matchEntire(entry)
        if (explicit != null) {
            val name = explicit.groupValues[1].lowercase()
            val type = when (explicit.groupValues[2].lowercase()) {
                "text" -> ArgumentType.TEXT
                "decimal" -> ArgumentType.DECIMAL
                "date" -> ArgumentType.DATE
                else -> throw IllegalArgumentException(LINKED_HINT)
            }
            RecordField(name, type)
        } else {
            val name = fieldName(entry)
            val hint = name.replace('_', ' ')
            val type = when {
                identifier.containsMatchIn(hint) -> ArgumentType.TEXT
                inferredDate.containsMatchIn(hint) -> ArgumentType.DATE
                inferredNumber.containsMatchIn(hint) -> ArgumentType.DECIMAL
                else -> ArgumentType.TEXT
            }
            RecordField(name, type)
        }
    }
    require(parsed.distinctBy { it.name }.size == parsed.size) { "Field names must be unique per screen." }
    require(parsed.first().type == ArgumentType.TEXT) { "The first field on each screen must be text." }
    return parsed
}

private fun formula(source: String, childFields: List<RecordField>): String {
    val name = Regex("""[a-z][a-z0-9_]{0,23}""")
    val fields = childFields.map { it.name }
    var expression = source
    fields.sortedByDescending { it.length }.forEach { field ->
        val phrase = field.split('_').joinToString("[ _]+") { Regex.escape(it) }
        expression = expression.replace(Regex("\\b$phrase\\b", RegexOption.IGNORE_CASE), field)
    }
    expression = expression.replace(Regex("\\btimes\\b|\\bmultiplied by\\b", RegexOption.IGNORE_CASE), " * ")
        .replace(Regex(" +plus +", RegexOption.IGNORE_CASE), " + ")
        .replace(Regex(" +minus +", RegexOption.IGNORE_CASE), " - ")
        .replace(Regex("\\bdivided by\\b", RegexOption.IGNORE_CASE), " / ")
    require(expression.length <= 120 && Regex("[a-z0-9_ +*/().-]+", RegexOption.IGNORE_CASE).matches(expression)) {
        "Use arithmetic over decimal child fields, such as quantity times price."
    }
    require(name.findAll(expression).all { it.value in fields }) { "A calculation may use only child fields." }
    require(fields.any { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(expression) } &&
        childFields.filter { Regex("\\b${Regex.escape(it.name)}\\b").containsMatchIn(expression) }
            .all { it.type == ArgumentType.DECIMAL }) { "A calculation can use only decimal child fields." }
    return expression.trim().replace(spaces, " ")
}

private fun label(value: String): String {
    val clean = value.trim().trimEnd('.')
    require(clean.length in 1..32 && Regex("""[a-z][a-z0-9 -]*""").matches(clean) &&
        clean.split(' ').all { it.isNotEmpty() }) { "Use a short screen name with letters and numbers." }
    return clean.replaceFirstChar(Char::uppercaseChar)
}

private fun fieldName(text: String): String {
    require(fieldText.matches(text)) { "Use a field name without punctuation." }
    val tokens = words.findAll(text.lowercase()).map { it.value }.toList()
    require(tokens.isNotEmpty() && tokens.size <= 4) { "Use a short field name." }
    val result = tokens.joinToString("_")
    require(Regex("[a-z][a-z0-9_]{0,23}").matches(result)) { "Use a lower_snake_case field name." }
    return result
}

private fun titleCase(value: String) = value.split(' ').joinToString(" ") { word ->
    word.replaceFirstChar(Char::uppercaseChar)
}
