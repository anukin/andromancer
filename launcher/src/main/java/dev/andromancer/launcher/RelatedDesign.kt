package dev.andromancer.launcher

import java.util.Collections

internal const val MAX_RELATED_ROWS = 10_000
internal const val MAX_RELATED_SCREENS = 3
internal const val FIRST_RELATED = 3

/** 0, 1 and 2 remain reserved for the original screens, even without a detail list. */
internal data class RelatedScreen(
    val label: String, val owner: Int, val fields: List<RecordField>, val formula: String? = null,
) {
    private fun evaluator() = LinkedSpec("Owner", listOf(RecordField("name", ArgumentType.TEXT)), label, fields, formula)

    fun checked(): RelatedScreen {
        require(label.isDisplayText(32)) { "Name the related list in up to 32 characters." }
        recordActions(fields)
        require(fields.first().type == ArgumentType.TEXT) { "Start each related list with a text field." }
        evaluator().validateFormula()
        return copy(fields = Collections.unmodifiableList(fields.toList()))
    }

    fun value(row: Record) = evaluator().value(row)
}

internal fun LinkedSpec.listNames(): Map<Int, String> = buildMap {
    put(0, parents)
    put(1, children)
    details?.let { put(2, it.label) }
    related.forEachIndexed { index, screen -> put(FIRST_RELATED + index, screen.label) }
}

internal fun LinkedSpec.relatedScreen(screen: Int) = requireNotNull(related.getOrNull(screen - FIRST_RELATED)) {
    "This list is no longer available. Reopen the app."
}

internal fun LinkedSpec.relatedChildren(owner: Int) = related.mapIndexedNotNull { index, screen ->
    if (screen.owner == owner) FIRST_RELATED + index to screen.label else null
}

internal fun LinkedSpec.checkedLists(): List<RelatedScreen> {
    if (related.isEmpty()) return emptyList()
    require(related.size <= MAX_RELATED_SCREENS) { "Use up to three additional lists." }
    val names = listNames()
    val used = names.filterKeys { it < FIRST_RELATED }.values.map(::linkedEntity).toMutableSet()
    return Collections.unmodifiableList(related.mapIndexed { index, screen ->
        require(screen.owner in names && screen.owner < FIRST_RELATED + index) {
            "Choose an existing screen as the owner of this list."
        }
        require(used.add(linkedEntity(screen.label))) { "Give each related list a distinct name." }
        screen.checked()
    })
}

private val listOpening = Regex("""^(?:please )?add (?:an? )?(?:(?:related )?list (?:called |named )?|[a-z][a-z0-9 -]{0,31} list under )""", RegexOption.IGNORE_CASE)
private val listRequest = Regex(
    """(?:please )?add (?:an? )?(?:(?:related )?list (?:called |named )?([a-z][a-z0-9 -]{0,31})|([a-z][a-z0-9 -]{0,31}) list) under ([a-z][a-z0-9 -]{0,31}) with (.{1,180}?)(?:\. ((?:total|sum) .{1,60}? per [a-z][a-z0-9 -]{0,31}))?\.?""",
    RegexOption.IGNORE_CASE,
)
private val unsupportedList = Regex("""\b(?:and then|or|not|never|without|send|delete|share|sync|charge card|export|upload|execute|run|automate|automatically|call|email them|notify|launch|open|move|remove)\b""", RegexOption.IGNORE_CASE)
private const val LIST_HINT = "Try “Add a list called Parts under Jobs with item, quantity and price. Total quantity times price per job.”"

internal fun LinkedSpec.relatedRequest(command: String): LinkedEdit.Related? {
    if (!listOpening.containsMatchIn(command)) return null
    require(command.isDisplayText(512) && !unsupportedList.containsMatchIn(command)) { LIST_HINT }
    val (prefixName, suffixName, under, fields, total) = requireNotNull(listRequest.matchEntire(command)) { LIST_HINT }.destructured
    val label = prefixName.ifBlank { suffixName }
    require('.' !in fields && !Regex("""\b(?:and|with|under|then|have|add)\b""", RegexOption.IGNORE_CASE)
        .containsMatchIn(label)) { LIST_HINT }
    val owner = requireNotNull(listNames().entries.singleOrNull { it.value.equals(under, true) }) {
        "Name the exact owner screen for this list."
    }
    val body = "Make a linked app called Design with $under and $label. $under have name. $label have $fields."
    val pair = requireNotNull(linkedRequest(if (total.isEmpty()) body else "$body $total.")?.linked) { LIST_HINT }
    val list = RelatedScreen(pair.children, owner.key, pair.childFields, pair.formula)
    val validated = copy(related = related + list).checkedLists().last()
    return LinkedEdit.Related(validated)
}

/** List specifications do not participate in the main book’s pricing, trigger or chart inference. */
internal fun splitBusinessLists(request: String): Pair<String, List<String>> {
    val sections = request.removeSuffix(".").split(Regex("""\.\s+(?=[a-z])""", RegexOption.IGNORE_CASE))
    val main = mutableListOf<String>()
    val lists = mutableListOf<String>()
    for (sentence in sections) {
        when {
            listOpening.containsMatchIn(sentence) -> lists += sentence
            lists.isNotEmpty() && (sentence.startsWith("Total ", true) || sentence.startsWith("Sum ", true)) ->
                lists[lists.lastIndex] += ". $sentence"
            else -> main += sentence
        }
    }
    if (lists.isEmpty()) return request to emptyList()
    require(lists.size <= MAX_RELATED_SCREENS && main.isNotEmpty()) { LIST_HINT }
    return main.joinToString(". ", postfix = ".") to lists
}
