package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Parsed locally. These requests never include SQL, components or a model-selected app ID. */
internal data class AppRequest(
    val kind: String,
    val action: String,
    val target: String? = null,
    val args: Map<String, String> = emptyMap(),
    val items: List<String> = emptyList(),
) {
    fun matches(app: RegisteredApp): Boolean {
        if (target != null && !app.title.equals(target, true)) return false
        if (kind != app.kind) return false
        val spec = app.actions.singleOrNull { it.name == action } ?: return false
        if (kind == "form") return matchesForm(app, spec)
        return when (action) {
            "insert" -> spec.required.keys == args.keys
            "sum" -> "eq.amount" in spec.optional && args.keys.all { it in spec.required || it in spec.optional }
            "summary", "sell", "receive", "total" -> false
            else -> true
        }
    }
}

private val itemWords = Regex("""[\p{L}\p{N}][\p{L}\p{N} '’.-]{0,119}""")
private val conjunction = Regex("""\s+and\s+|,\s*""", RegexOption.IGNORE_CASE)
private val add = Regex("""add (.+?) to (?:my |the )?(.+ list|list)""", RegexOption.IGNORE_CASE)
private val remove = Regex("""remove (.+?) from (?:my |the )?(.+ list|list)""", RegexOption.IGNORE_CASE)
private val summary = Regex("""(?:show )?summary of (.+)""", RegexOption.IGNORE_CASE)
private val show = Regex("""(?:what(?:'s| is) (?:on|in)|show|read)(?: me)? (?:my |the )?(.+ list|list)""", RegexOption.IGNORE_CASE)
private val counter = Regex("""(increment|undo|read|what's|what is) (?:my |the )?(.+ counter|counter)""", RegexOption.IGNORE_CASE)
private val amount = """([0-9]{1,9}(?:\.[0-9]{1,2})?)"""
private val spend = Regex("""(?:i )?spent [$]?$amount (?:on|for) (.+?)(?: (today|yesterday))?""", RegexOption.IGNORE_CASE)
private val cost = Regex("""add (.+?) for [$]?$amount""", RegexOption.IGNORE_CASE)
private val spending = Regex("""how much (?:did i spend|have i spent)(?: on (.+?))?(?: (today|yesterday|this week|this month))?""", RegexOption.IGNORE_CASE)

internal fun isLiteralEntry(input: String): Boolean {
    val request = try { parseCommand(input) } catch (_: IllegalArgumentException) { return false }
    return request != null && (request.kind == "list" && request.action in setOf("append", "remove") ||
        request.kind == "form" && request.action == "insert")
}

private fun item(text: String): String {
    require(itemWords.matches(text) && text == text.trim() &&
        !Regex("""\b(?:and|then|instead|except)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
        "Use a single item or category name."
    }
    return text
}

internal fun parseCommand(
    input: String, today: LocalDate = LocalDate.now(), weekStart: DayOfWeek = DayOfWeek.MONDAY,
): AppRequest? {
    require(input.length <= 512) { "Use a shorter request." }
    // Parse named fields before the legacy command normalizer changes punctuation in their values.
    parseFormCommand(input)?.let { return it }
    val text = input.trim().trimEnd('.', '?', '!').replace('’', '\'')
        .replace(Regex("""\s+"""), " ").replaceFirst(Regex("^please ", RegexOption.IGNORE_CASE), "")
    add.matchEntire(text)?.destructured?.let { (values, name) ->
        val items = conjunction.split(values).map(::item)
        require(items.size in 1..10) { "Add up to ten items at once." }
        return AppRequest("list", "append", name, items = items)
    }
    remove.matchEntire(text)?.destructured?.let { (value, name) ->
        return AppRequest("list", "remove", name, items = listOf(item(value)))
    }
    summary.matchEntire(text)?.let { return AppRequest("form", "summary", it.groupValues[1]) }
    show.matchEntire(text)?.let { return AppRequest("list", "read", it.groupValues[1]) }
    counter.matchEntire(text)?.destructured?.let { (verb, name) ->
        val action = when (verb.lowercase()) {
            "increment", "undo" -> verb.lowercase()
            else -> "read"
        }
        return AppRequest("counter", action, name)
    }
    fun expense(amount: String, category: String, date: LocalDate) = AppRequest("records", "insert",
        args = mapOf("amount" to amount, "category" to item(category), "date" to date.toString()))
    spend.matchEntire(text)?.destructured?.let { (amount, category, day) ->
        return expense(amount, category, if (day.equals("yesterday", true)) today.minusDays(1) else today)
    }
    cost.matchEntire(text)?.destructured?.let { (category, amount) -> return expense(amount, category, today) }
    spending.matchEntire(text)?.destructured?.let { (category, period) ->
        val start = when (period.lowercase()) {
            "today" -> today
            "yesterday" -> today.minusDays(1)
            "this week" -> today.with(TemporalAdjusters.previousOrSame(weekStart))
            "this month" -> today.withDayOfMonth(1)
            else -> null
        }
        return AppRequest("records", "sum", args = buildMap {
            put("field", "amount")
            if (category.isNotEmpty()) put("eq.category", item(category))
            if (start != null) {
                put("from.date", start.toString())
                put("to.date", if (period.equals("yesterday", true)) start.toString() else today.toString())
            }
        })
    }
    return null
}

internal fun AppRequest.calls(app: SavedApp): List<AppCall> {
    require(matches(registerApp(app.id, app.revision, app.definition))) { "Check the app and its actions." }
    fun call(values: Record) = AppCall(app.id, app.revision, action, values)
    return when (action) {
        "sell", "receive" -> listOf(stockAdjustment(app))
        "append" -> {
            require(items.size in 1..10) { "Add one to ten items." }
            items.map { call(mapOf("value" to it)) }
        }
        "remove" -> {
            val matches = app.data.items.indices.filter { app.data.items[it].equals(items.single(), true) }
            require(matches.isNotEmpty()) { "That item is missing." }
            require(matches.size == 1) { "Multiple items match. Remove one by position in the app." }
            val index = matches.single()
            listOf(call(mapOf("value" to app.data.items[index], "position" to (index + 1).toString())))
        }
        else -> listOf(call(args))
    }
}

internal fun answer(result: ActionResult): String = when (result) {
    is ActionResult.Count -> "Count · ${result.value}"
    is ActionResult.Items -> result.values.joinToString(", ").ifEmpty { "The list is empty." }
    is ActionResult.Sum -> "Total · ${result.value}"
    is ActionResult.Rows -> result.values.joinToString("\n") { it.values.joinToString(" · ") }
        .ifEmpty { "No matching records." }
}
