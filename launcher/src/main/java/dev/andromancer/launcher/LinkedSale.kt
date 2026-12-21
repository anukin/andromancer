package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

/** The only supported cross-app write links one new invoice line to one explicit stock deduction. */
internal data class EntryOrder(val request: EntryRequest, val stockTitle: String? = null)

private val deduction = Regex(""" and deduct (?:it |them )?from """, RegexOption.IGNORE_CASE)
private val stockName = Regex("""[A-Za-z][A-Za-z0-9 '-]{0,47}""")

internal fun parseEntryOrder(input: String): EntryOrder? {
    val raw = input.trim()
    val parts = raw.split(deduction)
    if (parts.size == 1 || !Regex("^(?:please,? +)?invoice ", RegexOption.IGNORE_CASE).containsMatchIn(raw)) {
        return parseEntryRequest(input)?.let { EntryOrder(it) }
    }
    val hint = "Name one stock app after “and deduct from”."
    require(parts.size == 2 && input.isDisplayText(512)) { hint }
    val invoice = requireNotNull(parseEntryRequest(parts[0]) as? EntryRequest.Invoice) { hint }
    val stock = parts[1].removeSuffix(".")
    require(stockName.matches(stock) && stock == stock.trim() &&
        !Regex("""\b(?:and|or|then|also|except|if|unless|instead|not)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(stock)) { hint }
    invoice.units()
    return EntryOrder(invoice, stock)
}

private fun EntryRequest.Invoice.units(): String {
    val n = RecordField("quantity", ArgumentType.DECIMAL).normalize(quantity)
    require(n.endsWith(".00") && n != "0.00") { "Use a positive whole quantity for stock." }
    return n.removeSuffix(".00")
}

internal fun EntryOrder.plans(designs: List<SavedDesign>): List<EntryPlan> {
    val sources = entryPlans(request, designs)
    if (stockTitle == null) return sources
    require(request is EntryRequest.Invoice) { "Start with a new invoice line." }
    val stocks = designs.filter { it.definition.title.equals(stockTitle, true) && it.definition.stockKey() != null }
    require(stocks.isNotEmpty()) { "Choose a stock app with one unique product name and adjustable units." }
    // App titles can repeat. Show the actual identities instead of picking the first matching title.
    return sources.flatMap { source -> stocks.map { stock -> source.copy(stock = stock) } }
}

internal fun SQLiteDatabase.prepareSale(stock: SavedDesign, request: EntryRequest): EntryChange {
    require(request is EntryRequest.Invoice) { "Start with a new invoice line." }
    val field = requireNotNull(stock.definition.stockKey()) { STOCK_KEY_HINT }
    val item = entryMatching(stock, field, request.job, "No single matching product. Check the item and app.")
    val units = request.units()
    // Review the exact same stock operation as the regular Sell button.
    val action = AppCall(stock.id, stock.revision, "sell", item.value.mapKeys { "old." + it.key } +
        mapOf("position" to "1", "units" to units))
    val sample = SavedApp(stock.id, stock.revision, stock.definition,
        AppData(records = listOf(item.value), budget = savedBudget(stock.id)))
    val after = executeAction(sample, action).data.records.single()
    return EntryChange(stock, recordVersion(stock.id), item.id, item.index + 1, item.value, after, units)
}
