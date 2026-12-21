package dev.andromancer.launcher

// Only these names cross the inference boundary. A section owns its existing A2UI controls,
// bindings and actions. Model output cannot supply labels, values, field names or callbacks.
internal enum class LayoutPart(val token: String, val meaning: String) {
    SUMMARY("summary", "totals, estimates or date selector"),
    ENTRY("entry", "input form for logging new records"),
    HISTORY("history", "saved records, recent entries or appointments"),
    ITEMS("items", "saved list and page controls"),
    ADD("add", "input for a new list item"),
    COUNT("count", "current number"),
    BUTTONS("buttons", "counter controls"),
    CLOCK("clock", "remaining time"),
    INTERVALS("intervals", "work and break durations"),
    CONTROLS("controls", "start, pause or reset"),
    RESULT("result", "answer display"),
    KEYS("keys", "number pad and operators"),
    CLEAR("clear", "clear button"),
    DAY("day", "daily agenda, availability and scheduling"),
    PEOPLE("people", "client or student directory and visit history"),
    REPORTS("reports", "revenue and attendance charts"),
}

internal fun LayoutPart.tabTitle(agenda: Boolean) = when (this) {
    LayoutPart.HISTORY -> if (agenda) "Agenda" else "Entries"
    LayoutPart.ENTRY -> if (agenda) "Add event" else "Add"
    LayoutPart.SUMMARY -> "Overview"
    else -> throw IllegalArgumentException(LAYOUT_INVALID)
}

internal enum class LayoutKind(vararg sections: LayoutPart) {
    BOOK(LayoutPart.DAY, LayoutPart.PEOPLE, LayoutPart.REPORTS),
    TRACKER(LayoutPart.SUMMARY, LayoutPart.ENTRY, LayoutPart.HISTORY),
    LIST(LayoutPart.ADD, LayoutPart.ITEMS),
    COUNTER(LayoutPart.COUNT, LayoutPart.BUTTONS),
    TIMER(LayoutPart.CLOCK, LayoutPart.INTERVALS, LayoutPart.CONTROLS),
    CALCULATOR(LayoutPart.RESULT, LayoutPart.KEYS, LayoutPart.CLEAR);

    val parts = sections.toList()

    companion object {
        fun forApp(design: Definition) = when {
            design.appointments != null -> BOOK
            design.kind == "list" -> LIST
            design.kind == "counter" -> COUNTER
            design.form?.mode == "timer" -> TIMER
            design.form?.mode == "keypad" -> CALCULATOR
            else -> TRACKER
        }
    }
}

internal const val LAYOUT_REFUSAL = "I couldn’t match that to a layout. Describe what should appear first."
internal const val LAYOUT_INVALID = "The layout didn’t pass the checks. Your current layout is unchanged."

internal class LayoutPlan private constructor(
    val kind: LayoutKind,
    val order: List<LayoutPart>,
    val compact: Boolean,
    val cards: Boolean,
    val openEntry: Boolean,
    val tabs: Boolean,
    val dateInput: String?,
    val code: String,
) {
    fun checkFor(design: Definition): LayoutPlan {
        require(kind == LayoutKind.forApp(design)) { LAYOUT_INVALID }
        val dated = design.fields.any { it.type == ArgumentType.DATE }
        require(dateInput == null || dated) { LAYOUT_INVALID }
        if (design.form?.mode == "calendar" && (tabs || dateInput != null)) {
            // The day switcher is shared by both views of a new calendar.
            require(dateInput != null && order.first() == LayoutPart.SUMMARY) { LAYOUT_INVALID }
        }
        return this
    }

    companion object {
        fun parse(kind: LayoutKind, code: String): LayoutPlan {
            require(code.length in 1..96) { LAYOUT_INVALID }
            val values = code.split('|')
            val tracker = kind == LayoutKind.TRACKER
            require(if (tracker) values.size in 4..5 else values.size == 3) { LAYOUT_INVALID }
            val order = values[0].split(',').map { token ->
                requireNotNull(kind.parts.singleOrNull { it.token == token }) { LAYOUT_INVALID }
            }
            require(order.size == kind.parts.size && order.containsAll(kind.parts)) { LAYOUT_INVALID }
            require(values[1] in setOf("compact", "roomy") && values[2] in setOf("cards", "flat")) { LAYOUT_INVALID }
            require(!tracker || values[3] in setOf("open", "button", "tabs")) { LAYOUT_INVALID }
            val dateInput = values.getOrNull(4)
            require(dateInput == null || dateInput == "picker" || dateInput == "typed") { LAYOUT_INVALID }
            return LayoutPlan(kind, order, values[1] == "compact", values[2] == "cards",
                tracker && values[3] != "button", tracker && values[3] == "tabs", dateInput, code)
        }
    }
}

private fun orders(parts: List<LayoutPart>): List<List<LayoutPart>> =
    if (parts.isEmpty()) listOf(emptyList()) else parts.flatMap { first ->
        orders(parts - first).map { listOf(first) + it }
    }

// Enumerate just the two or six valid permutations for this app. The grammar is built from
// constants, never the request. Strictly parse the response again before preview and on load.
internal fun layoutGrammar(kind: LayoutKind): String {
    val arrangements = orders(kind.parts).joinToString(" | ") { parts ->
        "\"" + parts.joinToString(",") { it.token } + "\""
    }
    val entry = if (kind == LayoutKind.TRACKER) """ ("|open" | "|button")""" else ""
    return """root ::= "unsupported" | ($arrangements) ("|compact" | "|roomy") ("|cards" | "|flat")$entry
"""
}

internal fun layoutPrompt(kind: LayoutKind, text: String): String {
    require(text.length <= 240 && text.trim().isDisplayText(240) && text.toByteArray().size <= 480 &&
        "<|" !in text && "|>" !in text && text.none { it.isISOControl() }) {
        "Use one short line of plain text for the layout."
    }
    val parts = kind.parts.joinToString("; ") { "${it.token} = ${it.meaning}" }
    val tracker = kind == LayoutKind.TRACKER
    val entry = if (tracker) "|entryMode" else ""
    val mode = if (tracker) """
Entry mode: open = form visible; button = form hidden.
If given a goal, put the section used for that task first. For frequent input start with the open form.""" else ""
    return """<|im_start|>system
Arrange the existing Android screen for this task. Return only section,section${if (kind.parts.size == 3) ",section" else ""}|spacing|style$entry
Use each section exactly once, from top to bottom. Sections: $parts.
For spacing use compact (tight, dense) or roomy (spacious).
For style use cards (panels) or flat (plain rows or dividers).$mode
Follow every clause. For unrelated requests, data changes or new features return unsupported.<|im_end|>
<|im_start|>user
${text.trim()}<|im_end|>
<|im_start|>assistant
"""
}

internal suspend fun proposeLayout(
    kind: LayoutKind, text: String, generate: suspend (String, String) -> String,
): LayoutPlan {
    val raw = generate(layoutPrompt(kind, text), layoutGrammar(kind))
    require(raw != "unsupported") { LAYOUT_REFUSAL }
    return LayoutPlan.parse(kind, raw).respectOrder(text)
}

// Keep the model's style, spacing and unspecified choices. Override the order only
// when the owner supplies an explicit relation between sections of this app.
private fun LayoutPlan.respectOrder(request: String): LayoutPlan {
    val uncertain = Regex("""\b(?:no|not|never|instead|without|unless|avoid|except|or|don't|don’t)\b""")
    val words = request.lowercase().replace(Regex("\\s+"), " ").split(Regex("[.!?;]"))
        .filterNot(uncertain::containsMatchIn).joinToString(". ")
    val names = kind.parts.associateBy { it.token }.toMutableMap()
    fun aliases(part: LayoutPart, vararg phrases: String) {
        if (part in kind.parts) for (phrase in phrases) names[phrase] = part
    }
    aliases(LayoutPart.KEYS, "number pad", "keypad", "digits")
    aliases(LayoutPart.RESULT, "answer")
    aliases(LayoutPart.CLEAR, "clear button")
    aliases(LayoutPart.ENTRY, "form", "input form")
    aliases(LayoutPart.HISTORY, "recent entries", "saved records")
    aliases(LayoutPart.ADD, "add field", "input box")
    aliases(LayoutPart.ITEMS, "saved list")
    aliases(LayoutPart.BUTTONS, "controls")
    aliases(LayoutPart.COUNT, "number")
    aliases(LayoutPart.CLOCK, "time left", "remaining time")
    aliases(LayoutPart.INTERVALS, "durations")
    val section = names.keys.sortedByDescending(String::length).joinToString("|", "(", ")")
    // A shared section may be both the right and left side of consecutive relations.
    val relative = Regex("""(?=\b$section (above|before|below|after) (?:the )?$section\b)""")
    val edges = relative.findAll(words).map { match ->
        val (a, relation, b) = match.destructured
        val pair = names.getValue(a) to names.getValue(b)
        if (relation in setOf("above", "before")) pair else pair.second to pair.first
    }.toList()
    val anchors = Regex("""\b$section (first|last)\b""").findAll(words).map { match ->
        names.getValue(match.groupValues[1]) to (match.groupValues[2] == "first")
    }.toList()
    if (edges.isEmpty() && anchors.isEmpty()) return this
    val candidates = orders(kind.parts).filter { parts ->
        edges.all { (a, b) -> parts.indexOf(a) < parts.indexOf(b) } &&
            anchors.all { (part, first) -> (if (first) parts.first() else parts.last()) == part }
    }
    require(candidates.isNotEmpty()) { "The section order conflicts. Describe one order from top to bottom." }
    if (order in candidates) return this
    // At most six permutations. Prefer the earliest available section from
    // the proposal so an unrelated third section stays in a predictable place.
    val chosen = candidates.minBy { parts -> parts.fold(0) { rank, part -> 3 * rank + order.indexOf(part) } }
    return LayoutPlan.parse(kind, chosen.joinToString(",") { it.token } + "|" + code.substringAfter('|'))
}
