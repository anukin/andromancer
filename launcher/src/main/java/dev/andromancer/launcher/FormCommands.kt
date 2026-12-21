package dev.andromancer.launcher

private val addEntry = Regex("""add\s+to\s+([^:]+):\s*(.*)""", RegexOption.IGNORE_CASE)
private val assignment = Regex("""([a-zA-Z][a-zA-Z0-9_]{0,23})\s*=\s*([^=]+)""")
private val adjustment = Regex("""(sell|receive) ([1-9][0-9]{0,8}) of (.+)""", RegexOption.IGNORE_CASE)
private val totalField = Regex("""show total ([a-zA-Z][a-zA-Z0-9_]{0,23}) in (.+)""", RegexOption.IGNORE_CASE)
private val title = Regex("[A-Za-z][A-Za-z0-9 '-]{0,47}")
private val polite = Regex("""^please\s+""", RegexOption.IGNORE_CASE)

private fun formTitle(value: String) = value.trim().also {
    require(title.matches(it)) { "Use the exact name of the saved form." }
}

/** No inferred target, position, missing field, or default value. The store validates types and rules. */
internal fun parseFormCommand(input: String): AppRequest? {
    val raw = input.trim().replaceFirst(polite, "")
    if (raw.startsWith("add to ", true) && (':' in raw || '=' in raw)) {
        val hint = "Try “Add to Stock: item=Box,units=3,price=10”. Use each field once."
        val (name, entries) = requireNotNull(addEntry.matchEntire(raw)) { hint }.destructured
        val fields = buildMap<String, String> {
            for (part in entries.split(',')) {
                val (key, value) = requireNotNull(assignment.matchEntire(part.trim())) { hint }.destructured
                val field = key.lowercase()
                require(field !in this && size < MAX_FIELDS && value.isDisplayText(MAX_ITEM_LENGTH)) { hint }
                put(field, value)
            }
        }
        return AppRequest("form", "insert", formTitle(name), fields)
    }
    val text = raw.trimEnd('.', '?', '!')
    if (text.startsWith("sell ", true) || text.startsWith("receive ", true)) {
        val hint = "Try “Sell 2 of Box from Stock” or “Receive 3 of Box into Stock”."
        val (verb, units, rest) = requireNotNull(adjustment.matchEntire(text)) { hint }.destructured
        val separator = if (verb.equals("sell", true)) " from " else " into "
        val parts = rest.split(separator, ignoreCase = true)
        require(parts.size == 2 && parts.first().isDisplayText(MAX_ITEM_LENGTH)) { hint }
        return AppRequest("form", verb.lowercase(), formTitle(parts.last()),
            mapOf("product" to parts.first(), "units" to units))
    }
    totalField.matchEntire(text)?.destructured?.let { (field, name) ->
        return AppRequest("form", "total", formTitle(name), mapOf("field" to field.lowercase()))
    }
    return null
}

internal fun AppRequest.matchesForm(app: RegisteredApp, spec: ActionSpec): Boolean {
    if (target == null || items.isNotEmpty()) return false
    return when (action) {
        "insert" -> spec.writes && spec.required.keys == args.keys
        "sell", "receive" -> spec.writes && args.keys == setOf("product", "units")
        "summary" -> !spec.writes && spec.required.isEmpty() && args.isEmpty()
        "total" -> !spec.writes && spec.required.keys == args.keys && args.keys == setOf("field") &&
            app.actions.none { it.name == "setBudget" && args.getValue("field") in it.required } &&
            app.actions.singleOrNull { it.name == "insert" }?.required?.get(args.getValue("field")) == ArgumentType.DECIMAL
        else -> false
    }
}

internal const val STOCK_KEY_HINT = "Use an inventory with a unique product name or code and adjustable units."
private val productKeys = setOf("item", "product", "part", "name", "code", "sku", "item_name", "item_code",
    "product_name", "product_code", "part_name", "part_code", "part_number", "item_sku", "product_sku")
private val stockAmounts = setOf("stock", "qty", "quantity", "units", "units_on_hand", "on_hand", "in_stock")

/** A unique customer or supplier is not the identity of the product. */
internal fun Definition.stockKey(): RecordField? {
    val spec = form ?: return null
    if (spec.pdf != null || spec.adjust !in stockAmounts) return null
    val key = spec.unique.singleOrNull()?.takeIf { it in productKeys } ?: return null
    return fields.singleOrNull { it.name == key && it.type == ArgumentType.TEXT }
}

/** The same role check applies in previews, direct saved commands and linked sales. */
private fun AppRequest.stockIndex(app: SavedApp): Int {
    val key = requireNotNull(app.definition.stockKey()) { STOCK_KEY_HINT }.name
    val product = args.getValue("product").lowercase()
    return requireNotNull(app.data.records.indices.singleOrNull {
        app.data.records[it].getValue(key).lowercase() == product
    }) { "No single matching item. Check its name or open the app." }
}

internal fun AppRequest.stockAdjustment(app: SavedApp): AppCall {
    val index = stockIndex(app)
    val old = app.data.records[index].mapKeys { "old." + it.key }
    return AppCall(app.id, app.revision, action, old +
        mapOf("position" to (index + 1).toString(), "units" to args.getValue("units")))
}

internal fun AppRequest.reply(app: SavedApp, result: ActionResult): String = when {
    kind == "form" && action == "insert" -> "Added entry · " + app.data.records.size
    kind == "form" && action in setOf("sell", "receive") -> {
        val field = requireNotNull(app.definition.form?.adjust)
        args.getValue("product") + " · " + app.data.records[stockIndex(app)].getValue(field) + " in stock"
    }
    else -> answer(result)
}
