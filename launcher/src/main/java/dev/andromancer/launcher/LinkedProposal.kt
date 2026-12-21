package dev.andromancer.launcher

internal val LINKED_GRAMMAR: String = """
root ::= "unsupported" | title "|" screen "|" parent "|" screen "|" child "|" formula
title ::= [A-Za-z0-9] [A-Za-z0-9 '-]{0,47}
screen ::= [A-Za-z] [A-Za-z0-9 '-]{0,31}
""".trimIndent()

private const val REQUEST_HINT = "Name two or three related screens. List their fields or ask Qwen to suggest fields."
private const val FIELD_HINT = "Use one to six distinct fields, including a text field on each screen."
private const val FORMULA_HINT = "Describe one total for the first screen using arithmetic on decimal fields from the second screen."
private const val PROPOSAL_HINT = "The model did not return a linked design that matches the request."

private val creation = Regex(
    """^(?:(?:can|could|would) you )?(?:please,? )?(?:make|build|create|design|generate) (?:me )?(?:an? )?""",
    RegexOption.IGNORE_CASE,
)
private val heading = Regex("""(.{1,60}?) with (.{1,32}?) and (.{1,32}?)""", RegexOption.IGNORE_CASE)
private val threeHead = Regex("""(.{1,60}?) with (.{1,32}?), *(.{1,32}?),? and (.{1,32}?)""", RegexOption.IGNORE_CASE)
private val namedTitle = Regex("""(?:linked )?(?:app|tracker|log) (?:called|named) (.+)""", RegexOption.IGNORE_CASE)
private val appTitle = Regex("""[A-Za-z0-9][A-Za-z0-9 '-]{0,47}""")
private val screenLabel = Regex("""[A-Za-z][A-Za-z0-9 '-]{0,31}""")
private val sharedScope = Regex("""\b(?:and|or|with|many|multiple|both|each|one|no|not|without|between|then|also|only)\b""")
private val otherApp = Regex("""\b(?:browser|calculator|calendar|cloud|counter|online|timer|website)\b""")
private val extraAction = Regex(
    """\b(?:automate|automatic(?:ally)?|background|backup|calculate|calendar|chart|copy|count|delete|export|fetch|forecast|forward|group|import|integrate|notify|open|pay|predict|print|publish|remind|save|send|share|sort|summarize|sync|track|upload|webhook)\b|\b(?:call|email|message|schedule) (?!dates?$|times?$|address(?:es)?$|numbers?$)""",
)
private val fieldList = Regex(""" *, *(?:and +)?| +and +""")
private val fieldShape = Regex("""[a-z][a-z0-9_ ]{0,23}""")
private val identifier = Regex(
    """\b(?:ids?|identifiers?|codes?|phones?|telephones?|mobiles?|emails?|email address(?:es)?|isbns?|skus?|upcs?|ssns?|urls?|zip|postal|serials?|references?|numbers?)$""",
)
private val decimalHint = Regex(
    """\b(?:quantit(?:y|ies)|price|amount|charge|fee|cost|rate|hours?|minutes?|units?|weight|length|width|height|tax|balance|salary|score|distance|duration|mileage|budget|percent(?:age)?|total|decimal)\b|^number of """,
)
private val dateHint = Regex("""\b(?:date|day|deadline|birthday|due|joined|created|updated)\b""")
private val declaredField = Regex("""(.+?)(?: *: *(text|decimal|date)| *\((text|decimal|date)\))""")
private val fieldOutput = Regex("""([a-z][a-z0-9_]{0,23}):([tnd])""")
private val formulaOutput = Regex("""[a-z0-9_ +*/().-]{1,120}""")
private val sentenceEnd = Regex("""[.!?;](?= +|$)""")
private val sentenceSpaces = Regex(" +")
private val totalClause = Regex(
    """(?:(?:show|display|calculate) (?:the )?)?(?:total|sum) (?:of )?(.+?) (?:per|for each|for every) (.+)""",
)
private val noTotal = Regex("""(?:no|without) (?:a )?(?:total|calculation|formula)""")
private val formulaOperators = mapOf("multiplied by" to "*", "times" to "*", "plus" to "+", "minus" to "-", "divided by" to "/")

private data class LinkedIntent(
    val title: String?, val parents: String, val parentFields: List<RecordField>,
    val children: String, val childFields: List<RecordField>, val formula: String?,
)

internal fun linkedPrompt(request: String): String {
    linkedIntent(request)
    return linkedChatPrompt(request)
}

private fun linkedChatPrompt(request: String) = """<|im_start|>system
Design one local app with two linked screens. Output exactly one compact line or unsupported.
Format: Title|Parents|field:t|Children|field:t,field:n|-
t means text, d means date, n means decimal. Use lowercase names with underscores. The first field on each screen must be text. Names, phone numbers, IDs and codes are text. One to six fields per screen.
If the user lists fields, use exactly those fields, once each. Do not invent fields or copy them from examples. If the user says Suggest fields, choose useful minimal fields. Each child automatically belongs to one parent. Never add parent identifiers or relationship fields to a child.
The last column must be - unless the user requests a total. For a total write the requested arithmetic on decimal fields of the second screen. Keep operands in order and parentheses. Write just the field for a single numeric total (fee, not sumfee). Never output aggregate functions or a program.
Example request: Build a workshop tracker with makers and jobs. Each maker has a name. Each job needs a label, units and cost. Total units times cost per maker.
Workshop Tracker|Makers|name:t|Jobs|label:t,units:n,cost:n|units*cost
Example request: Create a hiking app with parks and trails. Each park has a name. Trails have title and distance.
Hiking App|Parks|name:t|Trails|title:t,distance:n|-
Example request: Design a studio app with artists and lessons. Suggest fields. Total fee per artist.
Studio App|Artists|name:t|Lessons|topic:t,date:d,fee:n|fee<|im_end|>
<|im_start|>user
$request<|im_end|>
<|im_start|>assistant
"""

internal fun parseLinkedProposal(request: String, raw: String): Definition = parseLinkedProposal(linkedIntent(request), raw)

internal class LinkedPlan(val prompt: String, val grammar: String, val example: String, val validate: (String) -> Definition)

private fun typedFields(key: String, fields: List<RecordField>): String {
    val choices = fields.map { field ->
        val kind = when (field.type) {
            ArgumentType.TEXT -> "t"
            ArgumentType.DECIMAL -> "n"
            ArgumentType.DATE -> "d"
            else -> throw IllegalArgumentException(FIELD_HINT)
        }
        val terminal = "${field.name}:$kind"
        require(fieldOutput.matches(terminal)) { FIELD_HINT }
        "\"$terminal\""
    }
    val labels = choices.filterIndexed { i, _ -> fields[i].type == ArgumentType.TEXT }
    if (choices.size == 1) return "$key ::= ${labels.single()}"
    val tail = " (\",\" $key-value){${choices.size - 1}}"
    return "$key ::= $key-label$tail\n$key-label ::= ${labels.joinToString(" | ")}\n" +
        "$key-value ::= ${choices.joinToString(" | ")}"
}

/** One request, no app library, field values or business preferences. */
internal fun planLinked(request: String): LinkedPlan {
    val header = linkedHeader(request)
    if (header.clauses[1].lowercase() in setOf("suggest fields", "choose fields")) {
        val scopes = if (header.third == null) listOf(header.parents) else listOf(header.parents, header.children)
        val totals = mutableMapOf<String, String>()
        for (clause in header.clauses.drop(2)) {
            val match = requireNotNull(totalClause.matchEntire(clause.lowercase())) { FORMULA_HINT }
            val target = scopes.singleOrNull { entityPattern(it).matches(match.groupValues[2]) }
            require(target != null && target !in totals) { FORMULA_HINT }
            totals[target] = match.groupValues[1].replace(' ', '_')
        }
        return suggestedLinkedPlan(header.title ?: header.description, header.parents, header.children,
            totals[header.parents], header.third, totals[header.children])
    }
    val intent = linkedIntent(request, header)
    // The parser checked every operator, field and literal. The model cannot invent a second sum.
    val literal = intent.formula?.let(::formulaMeaning) ?: "-"
    require(formulaOutput.matches(literal)) { FORMULA_HINT }
    val grammar = listOf(LINKED_GRAMMAR, typedFields("parent", intent.parentFields),
        typedFields("child", intent.childFields), "formula ::= \"$literal\"").joinToString("\n")
    return LinkedPlan(linkedChatPrompt(request), grammar, linkedChatPrompt("Example")) {
        parseLinkedProposal(intent, it)
    }
}

internal suspend fun proposeLinked(request: String, generate: suspend (String, String) -> String): Definition {
    val plan = planLinked(request)
    return plan.validate(generate(plan.prompt, plan.grammar))
}

private fun parseLinkedProposal(intent: LinkedIntent, raw: String): Definition {
    require(raw.isDisplayText(600)) { PROPOSAL_HINT }
    val pieces = raw.split('|', limit = 7)
    require(pieces.size == 6) { PROPOSAL_HINT }
    val (title, parents, parentFields, children, childFields) = pieces
    require(appTitle.matches(title) && screenLabel.matches(parents) && screenLabel.matches(children)) { PROPOSAL_HINT }
    require(intent.title == null || title.equals(intent.title, ignoreCase = true)) { PROPOSAL_HINT }
    require(linkedEntity(parents) == linkedEntity(intent.parents) && linkedEntity(children) == linkedEntity(intent.children)) { PROPOSAL_HINT }
    val parentSchema = proposalFields(parentFields, intent.parentFields)
    val childSchema = proposalFields(childFields, intent.childFields)
    val formula = pieces[5].takeUnless { it == "-" }
    require(formula == null || formula.isDisplayText(120) && formulaOutput.matches(formula)) { PROPOSAL_HINT }
    require(formula?.let(::formulaMeaning) == intent.formula?.let(::formulaMeaning)) { FORMULA_HINT }
    return linkedDefinition(title, LinkedSpec(parents, parentSchema, children, childSchema, formula))
}

private fun proposalFields(raw: String, expected: List<RecordField>): List<RecordField> {
    val fields = raw.split(',', limit = MAX_FIELDS + 1)
    require(fields.size == expected.size) { PROPOSAL_HINT }
    val parsed = fields.map { entry ->
        val match = fieldOutput.matchEntire(entry) ?: throw IllegalArgumentException(PROPOSAL_HINT)
        val (name, code) = match.destructured
        val type = when (code) {
            "t" -> ArgumentType.TEXT
            "n" -> ArgumentType.DECIMAL
            "d" -> ArgumentType.DATE
            else -> error("Invalid linked field code")
        }
        RecordField(name, type)
    }
    require(parsed.toSet() == expected.toSet() && parsed.first().type == ArgumentType.TEXT) { PROPOSAL_HINT }
    return parsed
}

private data class LinkedHeader(val title: String?, val description: String, val parents: String,
    val children: String, val clauses: List<String>, val third: String? = null)

internal fun mentionsLinkedDesign(request: String): Boolean {
    val text = request.trim().replace(sentenceSpaces, " ")
    val prefix = creation.find(text) ?: return false
    val sentences = text.split(sentenceEnd)
    if (sentences.size < 2) return false
    val first = sentences.first().drop(prefix.value.length)
    val header = threeHead.matchEntire(first) ?: heading.matchEntire(first) ?: return false
    val contents = sentences.drop(1).map { it.trim().lowercase() }
    if (contents.any { it.startsWith("suggest fields") || it.startsWith("choose fields") }) return true
    return header.groupValues.drop(2).any { label ->
        val clause = fieldsClause(entityPattern(label))
        contents.any { clause.matches(it) }
    }
}

private fun linkedHeader(request: String): LinkedHeader {
    require(request.isDisplayText(512) && request.none { it in "<>|" }) { REQUEST_HINT }
    val clauses = request.replace('’', '\'').split(sentenceEnd).map(String::trim).dropLastWhile(String::isEmpty)
    require(clauses.size in 2..5 && clauses.all { it.isNotBlank() }) { REQUEST_HINT }
    return readLinkedHeader(clauses)
}

/** Share title and screen validation when a fully specified chain uses the short “a salon app” heading. */
internal fun describedChainTitle(first: String): String? {
    if (!creation.containsMatchIn(first)) return null
    val header = readLinkedHeader(listOf(first))
    if (header.third == null) return null
    return header.title ?: when (header.description) {
        "app", "linked app" -> header.parents
        else -> header.description
    }
}

private fun readLinkedHeader(clauses: List<String>): LinkedHeader {
    val header = clauses.first().replace(sentenceSpaces, " ")
    val prefix = creation.find(header) ?: throw IllegalArgumentException(REQUEST_HINT)
    val first = header.drop(prefix.value.length)
    val head = threeHead.matchEntire(first) ?: heading.matchEntire(first) ?: throw IllegalArgumentException(REQUEST_HINT)
    val (app, parents, children) = head.destructured
    val third = head.groupValues.getOrNull(4)
    val title = namedTitle.matchEntire(app)?.groupValues?.get(1)
    val appDescription = app.lowercase()
    require(appTitle.matches(title ?: app) && !sharedScope.containsMatchIn(appDescription) &&
        !otherApp.containsMatchIn(appDescription) && !extraAction.containsMatchIn(appDescription)) { REQUEST_HINT }
    val labels = listOfNotNull(parents, children, third)
    require(labels.all {
        val screen = it.lowercase()
        screenLabel.matches(it) && !sharedScope.containsMatchIn(screen) && !extraAction.containsMatchIn(screen)
    } &&
        labels.distinctBy(::linkedEntity).size == labels.size) { REQUEST_HINT }
    return LinkedHeader(title, app, parents, children, clauses, third)
}

private fun linkedIntent(request: String, header: LinkedHeader = linkedHeader(request)): LinkedIntent {
    require(header.third == null) { "Use Suggest fields for three screens or specify the complete design on Home." }
    val (title, _, parents, children, clauses) = header
    val parent = entityPattern(parents)
    val child = entityPattern(children)
    val parentClause = fieldsClause(parent)
    val childClause = fieldsClause(child)
    val relationship = Regex(
        """(?:each |every )?$parent (?:can have|has|have) (?:many|multiple) $child|(?:each |every )?$child belongs? to (?:exactly )?one $parent""",
    )
    var parentFields: List<RecordField>? = null
    var childFields: List<RecordField>? = null
    var relationshipSeen = false
    var totalSeen = false
    var total: MatchResult? = null
    for (sentence in clauses.drop(1)) {
        val clause = sentence.lowercase().replace(sentenceSpaces, " ")
        val parentMatch = parentClause.matchEntire(clause)
        val childMatch = childClause.matchEntire(clause)
        val totalMatch = totalClause.matchEntire(clause)
        when {
            relationship.matches(clause) && !relationshipSeen -> relationshipSeen = true
            parentMatch != null && parentFields == null -> parentFields = requestFields(parentMatch.fieldNames())
            childMatch != null && childFields == null -> childFields = requestFields(childMatch.fieldNames())
            !totalSeen && (totalMatch != null || noTotal.matches(clause)) -> {
                total = totalMatch
                totalSeen = true
            }
            else -> throw IllegalArgumentException(REQUEST_HINT)
        }
    }
    val parentSchema = requireNotNull(parentFields) { REQUEST_HINT }
    val childSchema = requireNotNull(childFields) { REQUEST_HINT }
    val formula = total?.let {
        require(parent.matches(it.groupValues[2])) { FORMULA_HINT }
        requestedFormula(it.groupValues[1], childSchema)
    }
    // This also checks the requested arithmetic, including its use of decimal child fields.
    LinkedSpec(parents, parentSchema.textFirst(), children, childSchema.textFirst(), formula).checked()
    return LinkedIntent(title, parents, parentSchema, children, childSchema, formula)
}

private fun List<RecordField>.textFirst() = sortedBy { it.type != ArgumentType.TEXT }

private fun surface(label: String) = label.lowercase().trim().replace(sentenceSpaces, " ")

internal fun linkedEntity(label: String): String {
    val name = surface(label)
    return when {
        name.endsWith("people") -> name.removeSuffix("people") + "person"
        name.endsWith("children") -> name.removeSuffix("children") + "child"
        name.endsWith("ies") -> name.dropLast(3) + "y"
        name.endsWith("sses") || name.endsWith("ches") || name.endsWith("shes") || name.endsWith("xes") -> name.dropLast(2)
        name.endsWith("s") && !name.endsWith("ss") && !name.endsWith("us") -> name.dropLast(1)
        else -> name
    }
}

private fun entityPattern(label: String): Regex {
    val singular = linkedEntity(label)
    val plural = when {
        singular.endsWith("person") -> singular.removeSuffix("person") + "people"
        singular.endsWith("child") -> singular.removeSuffix("child") + "children"
        singular.endsWith("y") && singular.lastIndex > 0 && singular[singular.lastIndex - 1] !in "aeiou" -> singular.dropLast(1) + "ies"
        singular.endsWith("ss") || singular.endsWith("ch") || singular.endsWith("sh") || singular.endsWith("x") -> singular + "es"
        else -> singular + "s"
    }
    return Regex(listOf(surface(label), singular, plural).distinct().joinToString("|", "(?:", ")", transform = Regex::escape))
}

private fun fieldsClause(screen: Regex) = Regex(
    """(?:for (?:each|every) $screen,? (?:keep|record|enter|store|log)|(?:each |every )?$screen (?:should )?(?:have|has|need|needs|include|includes)) (.+)|(?:record|keep|enter|store|log) (.+?) for (?:each|every) $screen""",
)

private fun MatchResult.fieldNames() = groupValues[1].ifEmpty { groupValues[2] }

private fun requestFields(source: String): List<RecordField> {
    val fields = source.removePrefix("fields ").removePrefix("their ").removePrefix("its ")
        .split(fieldList, limit = MAX_FIELDS + 1)
    require(fields.size in 1..MAX_FIELDS) { FIELD_HINT }
    return fields.map { entry ->
        val field = entry.trim().removePrefix("a ").removePrefix("an ").removePrefix("the ")
        val declared = declaredField.matchEntire(field)
        val name = (declared?.groupValues?.get(1) ?: field).trim().replace('_', ' ').replace("e-mail", "email")
        val declaredType = declared?.groupValues?.let { it[2].ifEmpty { it[3] } }
        val identifierField = identifier.containsMatchIn(name)
        require(fieldShape.matches(name) && name.split(' ').size <= 4 && !sharedScope.containsMatchIn(name) &&
            !extraAction.containsMatchIn(name)) { FIELD_HINT }
        val type = when {
            identifierField -> ArgumentType.TEXT
            declaredType == "text" -> ArgumentType.TEXT
            declaredType == "decimal" -> ArgumentType.DECIMAL
            declaredType == "date" || dateHint.containsMatchIn(name) -> ArgumentType.DATE
            decimalHint.containsMatchIn(name) -> ArgumentType.DECIMAL
            else -> ArgumentType.TEXT
        }
        require(!identifierField || declaredType == null || declaredType == "text") { FIELD_HINT }
        RecordField(name.replace(' ', '_'), type)
    }.also { require(it.distinctBy(RecordField::name).size == it.size && it.any { field -> field.type == ArgumentType.TEXT }) { FIELD_HINT } }
}

private fun requestedFormula(source: String, fields: List<RecordField>): String {
    var expression = source
    for (field in fields.sortedByDescending { it.name.length }) {
        val phrase = field.name.split('_').joinToString("[ _]+", transform = Regex::escape)
        expression = expression.replace(Regex("\\b$phrase\\b"), field.name)
    }
    for ((word, operator) in formulaOperators) expression = expression.replace(Regex("\\b$word\\b"), operator)
    require(formulaOutput.matches(expression)) { FORMULA_HINT }
    return expression.trim()
}

private fun formulaMeaning(expression: String): String = expression.replace(" ", "")
