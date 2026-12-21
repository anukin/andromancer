package dev.andromancer.launcher

import java.math.BigDecimal
import java.time.LocalDate

internal fun formActions(fields: List<RecordField>, spec: FormSpec): List<ActionSpec> {
    if (fields.isEmpty()) return emptyList()
    val row = fields.associate { it.name to it.type }
    val target = row.mapKeys { "old." + it.key } + ("position" to ArgumentType.POSITION)
    return buildList {
        add(ActionSpec("insert", true, row))
        add(ActionSpec("update", true, target + row))
        add(ActionSpec("delete", true, target))
        spec.budgetField?.let { add(ActionSpec("setBudget", true, mapOf(it to ArgumentType.DECIMAL))) }
        if (spec.adjust != null) {
            for (action in listOf("receive", "sell")) {
                add(ActionSpec(action, true, target + ("units" to ArgumentType.DECIMAL)))
            }
        }
        if (fields.any { it.type == ArgumentType.DECIMAL && it.name != spec.budgetField }) {
            add(ActionSpec("total", false, mapOf("field" to ArgumentType.TEXT)))
        }
        add(ActionSpec("summary", false))
    }
}

internal fun List<Record>.groupedByField(field: String): Collection<List<Record>> =
    groupBy { it.getValue(field).lowercase() }.values

/** PDF and UI must agree on the exact recipient. General categories still ignore case. */
internal fun FormSpec.breakdown(rows: List<Record>, today: LocalDate = LocalDate.now()): Map<String, List<String>> {
    val field = group ?: return emptyMap()
    val shown = metrics.filter { it.op in setOf("count", "sum", "streak", "product") }
    if (shown.isEmpty()) return emptyMap()
    val groups = if (field == pdf) rows.groupBy { it.getValue(field) }.values else rows.groupedByField(field)
    return groups.associate { entries ->
        entries.first().getValue(field) to shown.map { "${it.label} ${metricValue(it, entries, today)}" }
    }
}

internal fun validateFormRows(spec: FormSpec, rows: List<Record>, budget: String? = null) {
    require(rows.size <= MAX_STORED_ROWS) { "Too many stored entries." }
    if (spec.unique.isNotEmpty()) {
        val keys = rows.map { row -> spec.unique.map { row.getValue(it).lowercase() } }
        require(keys.distinct().size == rows.size) { "That entry already exists." }
    }
    fun checkNumber(name: String, value: String) {
        if (name in spec.whole) require(value.endsWith(".00")) { "Enter a whole number for $name." }
        if (name in spec.positive) require(value.toBigDecimal().signum() > 0) {
            "Enter a positive number for $name."
        }
    }
    if (budget != null) {
        val field = requireNotNull(spec.budgetField)
        require(RecordField(field, ArgumentType.DECIMAL).normalize(budget) == budget) { "Invalid saved budget." }
        checkNumber(field, budget)
    }
    for (row in rows) row.forEach { (name, value) -> checkNumber(name, value) }
    // Uniqueness is global. Exercise every metric input, including loan terms, in
    // bounded groups. These are validation results only. SQLite computes actual totals.
    if (rows.size <= MAX_ITEMS) spec.metrics.forEach { metricValue(it, rows, budget = budget) }
    else rows.chunked(MAX_ITEMS).forEach { batch ->
        spec.metrics.forEach { metricValue(it, batch, budget = budget) }
    }
}

internal fun executeForm(definition: Definition, data: AppData, action: String, args: Record): Execution {
    val spec = requireNotNull(definition.form)
    val rows = data.records.toMutableList()
    if (action == "total") {
        val field = args.getValue("field")
        require(field != spec.budgetField && RecordField(field, ArgumentType.DECIMAL) in definition.fields) {
            "Choose a numeric entry field. Use the summary for the current budget."
        }
        return Execution(data, ActionResult.Sum(field, total(rows, field)), false)
    }
    if (action == "summary") {
        invoiceIssue(definition)?.let { throw IllegalArgumentException(it) }
        val lines = mutableListOf("Entries · " + rows.size)
        for (metric in spec.metrics) {
            if (metric.op == "count") continue
            val group = spec.group
            if (group != null && metric.op == "streak") {
                rows.groupedByField(group).forEach { groupRows ->
                    lines.add(groupRows.first().getValue(group) + " · " + metricValue(metric, groupRows))
                }
            } else lines.add(metric.label + " · " + metricValue(metric, rows, budget = data.budget))
        }
        return Execution(data, ActionResult.Items(lines), false)
    }
    fun entry() = normalizeRecord(definition.fields, definition.fields.associate { it.name to args.getValue(it.name) })
    var budget = data.budget
    if (action == "setBudget") {
        val field = requireNotNull(spec.budgetField)
        budget = RecordField(field, ArgumentType.DECIMAL).normalize(args.getValue(field))
    } else if (action == "insert") {
        require(rows.size < MAX_ITEMS) { "This form is full." }
        val record = entry()
        rows.add(record)
        spec.budgetField?.let { budget = record.getValue(it) }
    } else {
        val position = args.getValue("position").toIntOrNull()
        require(position != null && position in 1..rows.size && args["position"] == position.toString()) {
            "Select an existing entry."
        }
        val index = position - 1
        val old = rows[index]
        require(old.all { (key, value) -> value == args["old.$key"] }) { "That entry changed. Reopen the app." }
        when (action) {
            "delete" -> rows.removeAt(index)
            "update" -> rows[index] = entry()
            "receive", "sell" -> {
                require(spec.pdf == null) { "A PDF invoice must not change inventory." }
                val field = requireNotNull(spec.adjust)
                val unitText = args.getValue("units")
                require(Regex("[1-9][0-9]{0,8}").matches(unitText)) { "Enter positive whole units." }
                val delta = BigDecimal(unitText)
                val amount = BigDecimal(old.getValue(field))
                val next = if (action == "sell") amount - delta else amount + delta
                require(next.signum() >= 0) { "Not enough units." }
                rows[index] = old + (field to next.toPlainString())
            }
            else -> throw IllegalArgumentException("That action is unavailable.")
        }
    }
    val next = validateData(definition, data.copy(records = rows, budget = budget))
    return Execution(next, ActionResult.Count(rows.size), true)
}
