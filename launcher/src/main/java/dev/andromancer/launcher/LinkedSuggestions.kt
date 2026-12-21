package dev.andromancer.launcher

// Only fixed, typed choices enter the native grammar. Never interpolate user or model text.
private fun names(vararg lines: String) = lines.flatMap { it.split(' ') }.toSet()
private val parentOptions = names(
    "phone email address city company category notes contact location description type genre",
    "specialty vehicle breed model variety species brand author artist color size birthday",
    "start_date budget year weight",
)
private val entryLabels = names(
    "title name service item product description location notes activity task topic reason",
    "subject destination category address treatment exercise route event job instrument style",
    "project method",
)
private val entryOptions = names(
    "date due_date start_date end_date time location description notes status duration hours",
    "quantity amount weight distance volume rate price cost fee pages rating score year genre",
    "size category method stylist technician provider material color artist publisher",
    "destination",
)
private val dates = names("birthday start_date date due_date end_date check_in")
private val money = names("charge amount rate price cost fee sales revenue payment income expense tax")
private val numbers = money + names(
    "duration hours minutes quantity weight distance volume pages rating score year units points budget mileage",
)

private fun suggestedField(key: String) = RecordField(key, when (key) {
    in dates -> ArgumentType.DATE
    in numbers -> ArgumentType.DECIMAL
    else -> ArgumentType.TEXT
})

private fun fieldPrompt(subject: String) = """<|im_start|>system
Suggest compact data entry forms for the subject given. Output a single line of short field names, with | separating the forms. The first form is a directory. Pick one or two useful attributes after name. For the related form start with a meaningful text label. Include date if useful. Avoid repeating a field. The link between forms and any required decimal field are already provided separately.
Examples:
Club. Teams and their matches.
name,city|description,date,score
Animal clinic. Pets and their treatments.
name,species,breed|treatment,date,provider
Habits. Goals and their milestones.
name,category|title,due_date,status<|im_end|>
<|im_start|>user
$subject<|im_end|>
<|im_start|>assistant
"""

private fun chainPrompt(subject: String) = """<|im_start|>system
Choose two useful fields for each of three connected Android forms. A > B > C means each A has a list of B and each B has a list of C. Work left to right. Describe the record on that screen alone. Never include the link or another screen as a field. The first field identifies a single record, such as a person by name, an object by model, an event by title or a transaction by reference. Use dates for events. Requested numeric fields are provided separately. Return three pairs of short names with | between screens.
Examples:
Studio. Clients > Sessions > Payments.
name,phone|service,date|reference,date
Schools. Classes > Students > Assessments.
name,location|name,email|topic,date
Workshop. Makers > Products > Materials.
name,city|product,description|name,quantity
Library. Authors > Books > Reviews.
name,genre|title,year|title,date<|im_end|>
<|im_start|>user
$subject<|im_end|>
<|im_start|>assistant
"""

private fun Set<String>.terminals() = joinToString(" | ") { "\"$it\"" }

internal fun suggestedLinkedPlan(title: String, parents: String, children: String, total: String?,
    third: String? = null, detailTotal: String? = null): LinkedPlan {
    require(listOfNotNull(total, detailTotal).all { it in numbers } && (third != null || detailTotal == null)) {
        "For suggested fields, ask for one numeric total per screen such as charge or hours."
    }
    val parent = parents.replaceFirstChar(Char::uppercaseChar)
    val child = children.replaceFirstChar(Char::uppercaseChar)
    val detail = third?.replaceFirstChar(Char::uppercaseChar)
    val app = (if (title.lowercase() in setOf("app", "tracker", "log", "linked app")) "$parent & $child" else title)
        .replaceFirstChar(Char::uppercaseChar)
    require(app.isDisplayText(48)) { "Use a shorter app name." }
    val reserved = linkedEntity(parents).replace(' ', '_')
    val middle = linkedEntity(children).replace(' ', '_')
    val lastKey = third?.let { linkedEntity(it).replace(' ', '_') }
    // Links already exist. Do not suggest, for example, a vehicle field on a customer
    // when Vehicles is its own screen. Reuse these exclusions when checking the response.
    val directory = if (lastKey == null) parentOptions - reserved else parentOptions - setOf(reserved, middle, lastKey)
    val otherScreens = setOfNotNull(reserved, lastKey)
    val labels = if (detail == null) entryLabels - reserved else
        (entryLabels + names("reference code model make registration opponent room guest")) - otherScreens
    val exclusions = when {
        total == null -> emptySet()
        detail != null -> numbers
        total in money -> money
        else -> setOf(total)
    }
    val choices = if (detail == null) entryOptions else
        entryOptions + names("phone email brand model variety species type breed check_in")
    val attributes = choices - exclusions - otherScreens
    val ancestors = setOf(reserved, middle)
    val detailLabels = (entryLabels + names("reference number code player guest type period")) - ancestors
    val detailOptions = entryOptions + names("period unit type")
    val detailAttributes = (if (detailTotal == null) detailOptions else detailOptions - numbers) - ancestors
    val grammar = if (detail == null) """
        root ::= "name," parent ("," parent)? "|" label "," child ("," child)?
        parent ::= ${directory.terminals()}
        label ::= ${labels.terminals()}
        child ::= ${attributes.terminals()}
    """.trimIndent() else """
        root ::= "name," parent "|" label "," child "|" dlabel "," detail
        parent ::= ${directory.terminals()}
        label ::= ${labels.terminals()}
        child ::= ${attributes.terminals()}
        dlabel ::= ${detailLabels.terminals()}
        detail ::= ${detailAttributes.terminals()}
    """.trimIndent()
    val prompt = if (detail == null) fieldPrompt("$app. $parent and their $child.")
        else chainPrompt("$app. $parent > $child > $detail.")
    val example = if (detail == null) fieldPrompt("Example") else chainPrompt("Example")
    return LinkedPlan(prompt, grammar, example) { raw ->
        val bad = "Qwen’s fields did not pass validation. Try a different description or enter the fields yourself."
        require(raw.isDisplayText(200)) { bad }
        val groups = raw.split('|', limit = 4)
        require(groups.size == if (detail == null) 2 else 3) { bad }
        fun fields(group: String, first: Set<String>, others: Set<String>, required: String? = null): List<RecordField> {
            val keys = group.split(',', limit = 4)
            val size = if (detail == null) 2..3 else 2..2
            require(keys.size in size && keys.toSet().size == keys.size &&
                keys.first() in first && keys.drop(1).all { it in others }) { bad }
            return (keys + listOfNotNull(required)).map(::suggestedField)
        }
        val first = fields(groups[0], setOf("name"), directory)
        val second = fields(groups[1], labels, attributes, total)
        val last = detail?.let { LinkedDetails(it, fields(groups[2], detailLabels, detailAttributes, detailTotal), detailTotal) }
        linkedDefinition(app, LinkedSpec(parent, first, child, second, total, last))
    }
}
