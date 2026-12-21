package dev.andromancer.launcher

/** Exercise cross-row constraints before the preview. Only synthetic records are used. */
internal fun probeFormBehavior(request: String, design: Definition) {
    val spec = requireNotNull(design.form)
    if (design.fields.isEmpty()) return
    val text = request.lowercase()
    val intent = FormRequest(request)
    val first = design.fields.associate { field ->
        field.name to when (field.type) {
            ArgumentType.TEXT -> "Example"
            ArgumentType.DATE -> "2024-02-29"
            else -> if (field.name == spec.budgetField) "100" else "2"
        }
    }
    var app = SavedApp(1, 1, design, AppData())
    fun write(action: String, args: Record) {
        val next = executeAction(app, AppCall(1, 1, action, args))
        require(next.writes)
        app = app.copy(data = next.data)
    }
    write("insert", first)
    fun sameDay(second: Record, message: String) {
        try {
            write("insert", second)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException(message)
        }
    }
    if (spec.mode == "calendar") {
        val labels = design.fields.filter { it.type == ArgumentType.TEXT }
        if (intent.oneEntryPerDay(labels.map { it.name }.toSet())) {
            val date = design.fields.single { it.type == ArgumentType.DATE }
            require(spec.unique == listOf(date.name)) { "Limit this calendar to one entry per date." }
        } else if (intent.namedCalendar || "same day" in text || intent.manyPerDay) {
            require(labels.isNotEmpty()) { "Include the event name." }
            sameDay(first + labels.associate { it.name to "Other" }, "Allow two different events on one day.")
        }
    }
    if (spec.budgetField != null && "expense" in text && "category" in text) {
        val balance = spec.metrics.single { it.op == "remaining" }
        val cost = balance.args.last()
        sameDay(first + (cost to "3.50"), "Allow multiple purchases in a category on one date.")
        require(metricValue(balance, app.data.records, budget = app.data.budget) == "94.50") {
            "Use separate fields for the budget and expense amount."
        }
    }
    val recipient = spec.pdf
    val grouped = spec.group
    // Use a different value only for an explicitly independent record ID.
    fun separateId(key: String) = spec.unique.filter { it != key && intent.protects(it) &&
        it.substringAfterLast('_') in setOf("id", "code", "number", "serial", "reference", "ref") &&
        design.fields.contains(RecordField(it, ArgumentType.TEXT)) }.associateWith { "Other" }
    if (recipient != null) {
        val ids = separateId(recipient)
        val columns = requireNotNull(invoiceColumns(design.fields))
        val item = requireNotNull(design.fields.firstOrNull {
            it.type == ArgumentType.TEXT && it.name != recipient && it.name !in ids
        }) {
            "Include separate fields for the customer and the line item."
        }.name
        val second = first + ids + mapOf(item to "Second", columns.quantity to "3", columns.price to "5")
        sameDay(second, "Allow two line items for one customer on the same date.")
        val unrelated = first + ids.mapValues { "Third" } + (recipient to "example")
        sameDay(unrelated, "Allow different customers to order the same item.")
        val bill = pdfContents(design, app.data.records, "Example")
        require(bill.lines.size == 2 && bill.total == "19.00") {
            "The invoice must total only the selected customer's two lines."
        }
        if (grouped == recipient) require(spec.breakdown(app.data.records).keys == setOf("Example", "example")) {
            "Group invoice totals by exact customer."
        }
    } else if (grouped != null && intent.totals && intent.money && intent.repeats &&
        spec.budgetField == null && spec.metrics.any { it.op == "sum" }) {
        val sum = spec.metrics.singleOrNull { it.op == "sum" }
            ?: throw IllegalArgumentException("Choose one amount to total.")
        sameDay(first + separateId(grouped), "Allow repeated payments of the same amount for $grouped.")
        require(metricValue(sum, app.data.records) == "4.00") { "Sum both entries in the same group." }
    }
    val units = spec.adjust
    if (units != null) {
        fun sell(count: String) {
            val old = app.data.records.first().mapKeys { "old." + it.key }
            write("sell", old + mapOf("position" to "1", "units" to count))
        }
        sell(first.getValue(units))
        require(app.data.records.first()[units] == "0.00") { "Selling the last unit should leave zero." }
        val refused = try {
            sell("1")
            false
        } catch (_: IllegalArgumentException) { true }
        require(refused) { "Stock must never be negative." }
    }
}
