package dev.andromancer.launcher

/** The planner never receives a Workspace, a store or a catalogue of saved apps. */
internal data class BusinessBrief(
    val request: String,
    val title: String? = null,
    val owners: String? = null,
    val entries: String? = null,
    val invoices: Boolean = false,
    val pricing: BusinessPrice? = null,
    val policy: BusinessPolicy = BusinessPolicy(),
    val listRequests: List<String> = emptyList(),
    val calculation: BusinessCalculation? = null,
    val layout: LayoutRequest? = null,
)

internal enum class BusinessPrice(val expression: String, val fields: List<String>, val description: String) {
    FEE("fee", listOf("fee"), "One fee per entry"),
    AMOUNT("amount", listOf("amount"), "One amount per entry"),
    PRICE("price", listOf("price"), "One price per entry"),
    COST("cost", listOf("cost"), "One cost per entry"),
    ITEMS("quantity * price", listOf("quantity", "price"), "Quantity × price"),
    HOURS("hours * rate", listOf("hours", "rate"), "Hours × rate"),
}

internal data class BusinessOutline(
    val title: String, val owners: String, val entries: String,
    val attribute: String?, val label: String, val extra: String?, val price: BusinessPrice, // Host-owned pricing vocabulary.
)

private val appName = Regex("[a-zA-Z][a-zA-Z0-9 '-]{0,47}")
private val screen = Regex("[a-zA-Z][a-zA-Z0-9 -]{0,31}")
private val textKey = Regex("[a-z][a-z_]{0,19}")
private val reservedKeys = setOf("amount", "fee", "price", "cost", "quantity", "rate", "hours",
    "net", "date", "status", "id", "total", "payment", "payments", "refund", "refunds", "paid", "balance", "tax", "discount")
private val unsafe = Regex(
    """\b(?:send|email\s+(?:my|them|the|a|an|each|invoices?)|text\s+(?:my|them|the|a|each|customers?)|call|sms|message|notify|whatsapp|sync|share|export|upload|online|webhook|cloud|gps|delete|remove|run (?:code|commands?)|execute|script|passwords?|tokens?|permissions?|banks?|cards?|stripe|paypal|charge (?:the|their|my|customers?)|collect payments?|transfers?|debit|credit|withdraw|pay|checkout|import|internet|websites?)\b""",
    RegexOption.IGNORE_CASE,
)
private const val CREATE_VERB = "(?:make|build|create|design|generate|set up|develop|put together|launch)"
private const val CREATE_BUSINESS = "(?:$CREATE_VERB|i (?:want|need|would like)|i['’]d like)"
private val route = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?$CREATE_BUSINESS\b""")
private val productWord = Regex("""\b(?:app|tracker|system|manager|tool|business)\b""")
private val explicitBusiness = Regex("""\b(?:business|management) (?:app|tool|system|tracker)\b""")
private const val TRACK_VERB = "(?:track(?:ing)?|manage|record|log|organize|keep track of|follow|list)"
private val activities = Regex("""\b(?:$TRACK_VERB|linking|connecting)\b""")
private const val ROLE = "([a-z][a-z0-9 -]{0,29}?s|people|children)"
private const val TWO_ROLES = "$ROLE(?:,? and |, | with | & )(?:their |my |our )?$ROLE\\b"
private val pair = Regex("""\b(?:$TRACK_VERB|store|with) (?:my |our |the )?$TWO_ROLES""")
private val forPair = Regex("""\bfor (?:my |our |the )?$TWO_ROLES""")
private val screensFirst = Regex("""\b(?:two )?screens?(?: called| named| should be| are| for)?[:,]? $TWO_ROLES""")
private val screensLast = Regex("""\b(?:use|set up|make|add|need|want) $TWO_ROLES (?:(?:as|for) (?:the )?)?(?:two )?screens?\b""")
private val nestedPair = Regex("""\b(?:$TRACK_VERB|with) (?:my |the )?$ROLE (?:under|within|for|(?:linked|tied|attached|connected) to|associated with) (?:my |the )?$ROLE\b""")
private val connecting = Regex("""\b(?:linking|connecting|attaching) (?:my |the )?$ROLE (?:to|with) (?:my |the )?$ROLE\b""")
private val relativeClause = Regex("""\b(?:we|i|who|which|that|whose|what|for|and|where|when|have|has|with|need|each|their|our|my|the|by|from|tracking|business|to)\b""")
private val navigation = Regex("""(?:^(?:start )?from home(?: and)?[:,]? | from home(?= (?:for|to|with|called|named)\b|[.!?]|$))""", RegexOption.IGNORE_CASE)
private val named = Regex("""\b(?:called|named) ([a-z][a-z0-9 '-]{0,47}?)(?=[.,!?:]| with | for | to |$)""",
    RegexOption.IGNORE_CASE)
private val directName = Regex("""\b(?i:$CREATE_VERB) (?:me )?([A-Z][a-zA-Z0-9'-]*(?: [A-Z][a-zA-Z0-9'-]*){0,4})(?= for | to | with |[.,!?])""")
private val subject = Regex(
    """^(?:(?:can|could|would) you )?(?:please,? )?(?:make|build|create|design|generate|i (?:want|need)) (?:me )?(?:an? |my )?([a-z][a-z0-9 '-]{0,44}?) (?:app|tracker|system|manager|tool)\b"""
)

private fun String.capitalizeWords() = split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }

private fun recordNames(key: String): List<String>? {
    val pairs = sequenceOf(screensFirst, screensLast, nestedPair, connecting, pair, forPair).flatMap { pattern ->
        pattern.findAll(key).map { match ->
            val labels = match.groupValues.drop(1).map { it.trim() }
            if (pattern == nestedPair || pattern == connecting) labels.reversed() else labels
        }
    }
    return pairs.firstOrNull { names ->
        names.none { relativeClause.containsMatchIn(it) } && !isNumericPair(names[0], names[1])
    }?.map { it.capitalizeWords() }
}

private fun businessHeading(request: String): String? {
    // Screen names later in the request must never be mistaken for the app title.
    val opening = navigation.replaceFirst(request, "").split(Regex("""[.!?;]"""))
        .firstOrNull { route.containsMatchIn(it.trim().lowercase()) }?.trim() ?: request
    val title = named.find(opening)?.takeUnless {
        opening.take(it.range.first).trimEnd().endsWith("screens", ignoreCase = true)
    }?.groupValues?.get(1)
    if (title != null) return title
    val subjectName = subject.find(opening.lowercase())?.groupValues?.get(1)?.removeSuffix(" management")
    return subjectName?.takeUnless { it in setOf("a", "an", "my", "our", "business", "management", "me", "me a", "me an") }
        ?.capitalizeWords() ?: directName.find(opening)?.groupValues?.get(1)
}

internal fun businessRequest(text: String): Boolean {
    val key = navigation.replaceFirst(text.lowercase().trim().replace(Regex("\\s+"), " "), "")
    val describing = Regex("""^(?:i|we) (?:run|manage|own|operate) (?:an? |my |our )?[^.]{2,60}[.,] """).containsMatchIn(key)
    if ("linked app" in key || "suggest fields" in key || "choose fields" in key ||
        Regex("""(?:^|[.!?] )[a-z][a-z0-9 -]{0,25}s have (?!been\b)""").containsMatchIn(key)) return false
    val screens = screensFirst.containsMatchIn(key) || screensLast.containsMatchIn(key)
    val tracking = activities.containsMatchIn(key)
    val related = nestedPair.containsMatchIn(key) || connecting.containsMatchIn(key)
    val pricedPair = (related || tracking && pair.containsMatchIn(key)) && pricingIntent(key, false).price != null
    val creating = key.split(Regex("""[.!?;] +""")).any {
        route.containsMatchIn(it) && (productWord.containsMatchIn(it) || screens || pricedPair)
    }
    if (!creating && !describing) return false
    if (explicitBusiness.containsMatchIn(key) || screens || pricedPair) return true
    if (tracking && (pair.containsMatchIn(key) || forPair.containsMatchIn(key) || related ||
        Regex("""\b(?:invoices?|dashboard|sales|discounts?|revenue)\b""").containsMatchIn(key))) return true
    val context = Regex("""\b(?:for (?:my|our)|business|clients?|customers?)\b""").containsMatchIn(key)
    return context && (tracking || "business" in key) && pricingIntent(key, false).price != null
}

private val ledgerWord = Regex("""\b(?:refunds?|payments?|balances?)\b""")
private const val LEDGER_ITEM = "(?:(?:partial |full |cash |invoice |outstanding |remaining )?(?:payments?|refunds?|balances?)|invoices?)"
private val ledgerRequest = Regex(
    """\b(?:record|track|log|keep(?: track of)?|include|with|add|manage) $LEDGER_ITEM(?:(?:, (?:and )?| and | & )$LEDGER_ITEM)*\b"""
)

// Only an explicit request to keep local records. Reject action or report language left outside the match.
private fun recordPayments(key: String): Boolean {
    if (!ledgerWord.containsMatchIn(key)) return false
    val verbs = Regex("""\b(?:process|charge|collect|take|issue refunds?|give refunds?|pay out|deposit|dispatch|trigger|request payments?|automatically (?:record|track|log|add)|auto[ -]?(?:refund|pay|record|log))\b""")
    require(!verbs.containsMatchIn(key) && !ledgerWord.containsMatchIn(ledgerRequest.replace(key, ""))) {
        "Only record money that already changed hands. Try “Track partial payments and refunds”."
    }
    return true
}

internal fun readBusinessBrief(input: String): BusinessBrief {
    val description = input.trim().replace(Regex("\\s+"), " ")
    require(description.isDisplayText(512) && description.none { it in "<>|" }) { "Describe your business in up to 512 characters." }
    val message = localDocumentRequests(description)
    require(!unsafe.containsMatchIn(message)) {
        "Keep this design local. Remove external actions, credentials or device commands before continuing."
    }
    val (content, layout) = splitBusinessLayout(message)
    val (book, lists) = splitBusinessLists(content)
    val (request, calculation, adjustment) = splitBusinessTerms(book)
    val key = request.lowercase()
    require(!Regex("""\b(?:don't|don’t|not|no|never|without|except|instead of|avoid|skip|disable|prevent|exclude|stop)\b""")
        .containsMatchIn(book.lowercase())) {
        "Describe just what you want included, so a negative instruction cannot be lost."
    }
    require(!Regex("""\b(?:tax|reminders?)\b""")
        .containsMatchIn(key)) { "Describe the records and invoices first. Add other actions separately." }
    reportQuery(key)
    val labels = recordNames(key)
    val heading = businessHeading(request)
    val invoices = recordPayments(key) || Regex("""\b(?:invoices?|invoiced|invoicing|billing)\b""").containsMatchIn(key)
    val policy = businessPolicy(key, invoices, adjustment)
    val pricing = pricingIntent(key, invoices)
    if (calculation != null) {
        require(priceFieldsAgree(key, calculation.fields)) {
            "Include all the price inputs in the formula, or remove the other pricing instructions."
        }
        calculation.checkCapacity(policy)
    }
    return BusinessBrief(request, heading, labels?.first(), labels?.last(), invoices, pricing.price.takeIf { calculation == null },
        policy, lists, calculation, layout)
}

internal fun BusinessBrief.localOutline(): BusinessOutline {
    val first = requireNotNull(owners) { "Name the two kinds of records. Try “Track members and classes”." }
    val second = requireNotNull(entries) { "Name the records kept for each $first entry." }
    val description = Regex("""\b(?:service|product|item|task|subject|topic|treatment)\b""").find(request.lowercase())?.value
        ?: "description"
    val label = if (calculation?.fields?.contains(description) == true) "description" else description
    return BusinessOutline(title ?: "$first and $second".take(48).trim(), first, second, null, label, null,
        pricing ?: BusinessPrice.AMOUNT)
}

private fun plannerPrompt(text: String) = """<|im_start|>system
Design a local business record book. Reply on one line:
App name|Owners|Entries|owner attribute|entry label|extra|price
Copy the requested app title and plural screen names. Home is the starting screen. If names are missing, choose specific terms for the business. Each owner has many entries. Label the work or item with descriptive text. Use - for the owner attribute and extra unless the user asks for those fields. Android adds dates, status, invoices and numbers. No contact fields or actions. The last token is FEE, PRICE, COST, AMOUNT, ITEMS for quantity times price or HOURS for hours times rate. Copy any supplied last token exactly.
Example: Track members and classes at a pottery studio. Last token: HOURS
Pottery Studio|Members|Classes|-|topic|-|HOURS<|im_end|>
<|im_start|>user
$text<|im_end|>
<|im_start|>assistant
"""

// Pick complete descriptive field names. A free prefix followed by a forced suffix
// caused incomplete words in the generated forms. Titles and screen names remain open.
private val entryLabels = listOf("description", "details", "service", "work", "item", "product",
    "task", "topic", "subject", "treatment", "title", "type", "category", "project", "reference",
    "method", "material", "activity", "notes", "job", "assignment", "work_type", "service_type",
    "item_name", "project_name", "order_number")
private fun List<String>.choices() = joinToString(" | ") { "\"$it\"" }
private val ownerAttributes = listOf("-", "category", "type", "group", "level", "region", "membership",
    "specialty", "brand", "model", "size", "notes")
private val extraFields = listOf("condition", "material", "method", "subject", "reference", "topic", "title")
private val descriptiveFields = """
attribute ::= ${ownerAttributes.choices()}
option ::= attribute | ${extraFields.choices()}
key ::= ${entryLabels.choices()}
""".trimIndent()

private val businessGrammar = """
root ::= title "|" screen "|" screen "|" attribute "|" key "|" option "|" price
title ::= [A-Za-z] [A-Za-z0-9 '-]{0,47}
screen ::= [A-Za-z] [A-Za-z0-9 -]{0,31}
$descriptiveFields
price ::= "FEE" | "PRICE" | "COST" | "AMOUNT" | "ITEMS" | "HOURS"
""".trimIndent()

private fun fieldPrompt(text: String) = """<|im_start|>system
Suggest text fields for a record book. Reply owner attribute|entry label|extra.
Label each entry with its work or item. Use - for unrequested attributes and extras. Android handles numbers, dates, status and invoices. No contact details.
Use notes for comments.<|im_end|>
<|im_start|>user
$text<|im_end|>
<|im_start|>assistant
"""

private val fieldGrammar = "root ::= attribute \"|\" key \"|\" option\n$descriptiveFields"
private val optionalFields = Regex("""\b(?:categor(?:y|ies)|type|group|level|region|membership|specialty|brand|model|size|note|comment|memo|condition|material|method|subject|reference|topic|title|extra|additional)s?\b""",
    RegexOption.IGNORE_CASE)

// Ordinary labels stay broad. Specialized labels (e.g. a treatment or order
// number) require that term in the request. Only constants enter the grammar.
private val generalLabels = setOf("description", "work", "service", "item", "product", "task", "subject", "topic", "activity")
private val namedLabels = entryLabels.associateWith { Regex("""\b${it.replace('_', ' ')}s?\b""", RegexOption.IGNORE_CASE) }

private fun labelPrompt(text: String) = """<|im_start|>system
Choose a short label for the main text box on this business form. Be specific about what happened at each entry. Return only the field name.<|im_end|>
<|im_start|>user
$text<|im_end|>
<|im_start|>assistant
"""

internal class BusinessPlanner(val brief: BusinessBrief) {
    // The hint is an enum from the pricing decision, never a saved field value. All six
    // alternatives remain in the grammar so independent trials can measure actual agreement.
    val prompt = plannerPrompt(brief.request + (brief.pricing?.let { "\nLast token: ${it.name}" } ?: ""))
    val grammar = businessGrammar
    val example = plannerPrompt("Example")

    // Preserve every choice supplied by the owner. The full prompt remains available
    // for open descriptions and for the separate unpinned evaluation of the model.
    val fieldsOnly = brief.title != null && brief.owners != null && brief.entries != null &&
        (brief.pricing != null || brief.calculation != null)

    suspend fun propose(infer: suspend (String, String, String) -> String): String {
        if (!fieldsOnly) return infer(prompt, grammar, example)
        val fields = if (optionalFields.containsMatchIn(brief.request)) {
            val answer = infer(fieldPrompt(brief.request), fieldGrammar, fieldPrompt("Example"))
            val parts = answer.split('|', limit = 4)
            require(parts.size == 3 && parts[0] in ownerAttributes && parts[1] in entryLabels &&
                (parts[2] in ownerAttributes || parts[2] in extraFields)) { "The model returned invalid fields." }
            answer
        } else {
            val defaults = when (brief.pricing) {
                BusinessPrice.HOURS, BusinessPrice.FEE -> generalLabels - setOf("product", "item")
                BusinessPrice.ITEMS -> setOf("item", "product", "description")
                else -> generalLabels
            }
            val labels = entryLabels.filter { it in defaults || namedLabels.getValue(it).containsMatchIn(brief.request) }
            val text = brief.request + "\nForm: ${brief.entries}"
            val key = infer(labelPrompt(text), "root ::= " + labels.choices(), labelPrompt("Example"))
            require(key in labels) { "The model returned an invalid entry label." }
            "-|$key|-"
        }
        // Adapt to the same strict parser and correction checks as a complete outline.
        // A custom formula owns its inputs and ignores the single-price placeholder.
        val pricing = brief.pricing ?: BusinessPrice.AMOUNT
        return "${brief.title}|${brief.owners}|${brief.entries}|$fields|${pricing.name}"
    }

    fun interpret(raw: String): BusinessOutline {
        val error = "The model did not return a usable record book. Check the description or use the built-in draft."
        require(raw.isDisplayText(200)) { error }
        val parts = raw.split('|', limit = 8)
        require(parts.size == 7 && appName.matches(parts[0]) && screen.matches(parts[1]) && screen.matches(parts[2]) &&
            parts.all { it == it.trim() } && parts[3] in ownerAttributes &&
            textKey.matches(parts[4]) && parts[5].let { it == "-" || textKey.matches(it) }) { error }
        val choice = requireNotNull(BusinessPrice.entries.singleOrNull { it.name == parts[6] }) { error }
        // Explicit labels and arithmetic have priority over the model's suggestions.
        return BusinessOutline(brief.title ?: parts[0], brief.owners ?: parts[1], brief.entries ?: parts[2],
            parts[3].takeUnless { it == "-" }, parts[4], parts[5].takeUnless { it == "-" }, brief.pricing ?: choice)
    }
}

private val privateKey = Regex("""(?:^|_)(?:phone|email|address|password|ssn|mobile|dob|card|birth|contact|pin|account)(?:_|$)""")

internal fun businessNumber(name: String): Boolean {
    val words = name.replace('_', ' ')
    return name !in setOf("name", "date", "status", "description", "net", "total", "id", "tax", "payment",
        "payments", "invoice", "invoices", "refund", "refunds", "discount", "balance", "paid", "true", "false",
        "plus", "minus", "times", "when", "then", "else", "if", "or", "and") &&
        !privateKey.containsMatchIn(name) && !unsafe.containsMatchIn(words)
}

internal fun BusinessOutline.checkTextFields(duplicates: Set<String> = emptySet()) {
    val attributes = listOfNotNull(label, extra, attribute)
    require(attributes.all { textKey.matches(it) && (it !in reservedKeys || it in duplicates) &&
        !unsafe.containsMatchIn(it.replace('_', ' ')) && !privateKey.containsMatchIn(it) }) {
        "Use descriptive text fields. Add private contact fields yourself after saving."
    }
}

internal fun BusinessBrief.design(outline: BusinessOutline): Definition {
    require((title == null || title == outline.title) && (owners == null || owners == outline.owners) &&
        (entries == null || entries == outline.entries) && (pricing == null || pricing == outline.price)) {
        "This proposal belongs to a different description."
    }
    require(appName.matches(outline.title) && listOf(outline.owners, outline.entries).all { screen.matches(it) } &&
        linkedEntity(outline.owners) != linkedEntity(outline.entries)) { "Use a short name and two distinct screens." }
    outline.checkTextFields()
    fun text(key: String) = RecordField(key, ArgumentType.TEXT)
    fun number(key: String) = RecordField(key, ArgumentType.DECIMAL)
    val date = RecordField("date", ArgumentType.DATE)
    val people = listOfNotNull(text("name"), outline.attribute?.let(::text))
    val detail = if (invoices) LinkedDetails("Invoices", listOf(text("label"), date, number("amount")), "amount") else null
    val events = buildList {
        add(text(outline.label))
        add(date)
        add(text("status"))
        addAll((calculation?.fields ?: outline.price.fields).map(::number))
        val room = MAX_FIELDS - if (policy.hasRule) 1 else 0
        if (size < room) outline.extra?.let { add(text(it)) }
    }
    val base = LinkedSpec(outline.owners, people, outline.entries, events, calculation?.expression ?: outline.price.expression, detail)
    var design = linkedDefinition(outline.title, withAnalytics(policy.apply(base)))
    for (list in listRequests) {
        val addition = requireNotNull(design.linked?.relatedRequest(list)) { "Check the additional list description." }
        design = design.editedLinkedDesign(addition)
    }
    if (layout != null) {
        val spec = requireNotNull(design.linked)
        design = linkedDefinition(design.title, spec.arranged(layout.resolve(spec)))
    }
    return design.also { encodeDefinition(it) }
}
