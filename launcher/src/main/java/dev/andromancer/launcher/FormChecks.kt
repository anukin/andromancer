package dev.andromancer.launcher

/** These constraints catch common mismatches. A successful check cannot prove free-text intent. */
private fun checkCapabilities(request: String, design: Definition) {
    val text = request.lowercase()
    val spec = requireNotNull(design.form)
    val fields = design.fields
    val words = text.split(Regex("[^a-z]+")).toSet()
    fun asks(vararg terms: String) = terms.any { it in words }
    fun metric(op: String) = spec.metrics.firstOrNull { it.op == op }?.args
    requireLocalForm(request)
    val names = fields.filter { it.type == ArgumentType.TEXT }.map { it.name }
    if (asks("loan", "amortized", "mortgage")) {
        val args = metric("payment")
        require(args != null && args.distinct().size == 3 &&
            (!text.contains("total interest") || metric("interest") == args) &&
            args[1] !in spec.positive && args[2] in spec.whole) {
            "Use a log with decimal principal and rate, whole months, payment and interest in that order. Allow zero rate."
        }
    } else if (asks("keypad") || (asks("calculator") && asks("digits", "divide", "arithmetic"))) {
        require(spec.mode == "keypad") { "Use a keypad with a descriptive title." }
    }
    if (asks("timer", "pomodoro")) require(spec.mode == "timer") { "Use timer with work and break in seconds." }
    if (request.isNotBlank() && spec.mode == "timer") {
        require(asks("timer", "timers", "pomodoro", "countdown", "interval", "intervals", "work", "break",
            "seconds", "minutes", "hours", "rest", "focus")) { "An interval timer alone cannot meet this request." }
    }
    if (asks("calendar")) {
        val intent = FormRequest(request)
        val daily = intent.oneEntryPerDay(names.toSet())
        require(spec.mode == "calendar" && (!intent.namedCalendar || (names.isNotEmpty() &&
            (daily || spec.unique != listOf(fields.single { it.type == ArgumentType.DATE }.name))))) {
            if (daily) "Use a calendar with a date and event text, unique by date."
            else "Use calendar with date and event text. Allow several events per day."
        }
    }
    if (asks("period", "periods", "cycle", "cycles") && asks("estimate", "predict", "forecast", "next")) {
        val date = metric("forecast")
        require(date != null && (!asks("duplicate", "duplicates") || spec.unique == date)) {
            "Use a date field with forecast and unique on that date."
        }
    }
    if (asks("habit", "habits") && asks("streak", "streaks")) {
        val date = metric("streak")?.single()
        require(date != null && spec.group in names && spec.unique.toSet() == setOf(spec.group, date)) {
            "Use a habit text field and a date. Group by habit, use streak on the date, unique on both together."
        }
    }
    if (asks("inventory", "stock") && asks("receive", "sell")) {
        require(spec.adjust != null && names.isNotEmpty() &&
            (!asks("value") || metric("product")?.let { spec.adjust in it && it.distinct().size == 2 } == true)) {
            "Use a whole quantity allowing zero, adjust for quantity and product of quantity and price."
        }
    }
    if (asks("expense", "expenses") && asks("budget")) {
        val pair = metric("remaining")
        require(pair != null && pair.distinct().size == 2 && pair.last() !in spec.whole &&
            pair.last() in spec.positive && metric("sum") == pair.takeLast(1) &&
            (!asks("category", "categories") || spec.group in names)) {
            "Include a decimal budget and positive decimal amount, remaining and sum, grouped by category."
        }
    }
    if (asks("note", "notes") && asks("body", "bodies")) require(names.size >= 2) {
        "Provide title and body as two text fields."
    }
    if (request.isNotBlank() && spec.mode == "keypad") {
        require(asks("calculator", "keypad", "arithmetic", "calculate", "math")) {
            "A keypad alone cannot meet this request."
        }
    }
    if (asks("pdf", "pdfs") || spec.pdf != null) {
        require(spec.pdf != null && names.size >= 2 && metric("product")?.distinct()?.size == 2) {
            "PDF needs customer and description text, quantity and unit price, product and pdf. Omit other calculations."
        }
    }
    if (spec.pdf != null) invoiceColumns(fields)?.let { columns ->
        require(!asks("whole") || columns.quantity in spec.whole) { "Use a whole quantity for this invoice." }
        require(!asks("decimal") || columns.price !in spec.whole) { "Use a decimal unit price for this invoice." }
    }
}

/** Run the same typed calls and serialization as a saved app, entirely in memory. */
internal fun checkFormRequest(request: String, raw: String): Definition {
    val design = validateDefinition(parseForm(raw))
    checkCapabilities(request, design)
    invoiceIssue(design)?.let { throw IllegalArgumentException(it) }
    require(parseDefinition(encodeDefinition(design)) == design) { "Design failed to reopen." }
    val spec = requireNotNull(design.form)
    when (spec.mode) {
        "keypad" -> require(KeypadState().press("2").press("+").press("3").press("=").display == "5")
        "timer" -> require(IntervalTimer(spec.workSeconds, spec.breakSeconds)
            .start(0L).reading(spec.workSeconds * 1000L).phase == "Break")
        else -> {
            val sample = design.fields.associate { field ->
                field.name to when (field.type) {
                    ArgumentType.TEXT -> "Example"
                    ArgumentType.DATE -> "2024-02-29"
                    else -> "2"
                }
            }
            val app = SavedApp(1, 1, design, AppData())
            val add = AppCall(1, 1, "insert", sample)
            val data = executeAction(app, add).data
            val reopened = app.copy(data = data.copy(records = decodeRecords(encodeRecords(data.records))))
            require(reopened.data == data && data.records.size == 1) { "Cannot reopen a sample entry." }
            require(!executeAction(reopened, AppCall(1, 1, "summary")).writes)
            fun rejected(call: AppCall) = try {
                executeAction(reopened, call)
                false
            } catch (_: IllegalArgumentException) { true }
            require(rejected(add.copy(arguments = sample + (sample.keys.first() to "")))) { "Invalid entry accepted." }
            if (spec.unique.isNotEmpty()) require(rejected(add)) { "Duplicate entry accepted." }
            val target = data.records.single().mapKeys { "old." + it.key } + ("position" to "1")
            require(executeAction(reopened, AppCall(1, 1, "delete", target)).data.records.isEmpty())
        }
    }
    return design
}

internal suspend fun proposeForm(request: String, generate: suspend (String) -> String): Definition {
    val first = generate(formMessage(request))
    return try {
        checkFormRequest(request, first)
    } catch (bad: IllegalArgumentException) {
        val message = formMessage(request, bad.message ?: "Check the fields and rules.")
        val revised = generate(message)
        checkFormRequest(request, revised)
    }
}
