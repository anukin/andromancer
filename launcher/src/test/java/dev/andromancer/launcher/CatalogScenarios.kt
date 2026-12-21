package dev.andromancer.launcher

import java.time.LocalDate

/** Benchmarks only. Exercise public form behaviour without sharing generation or repair logic. */
internal fun verifyScenario(name: String, design: Definition) {
    val reopened = parseDefinition(encodeDefinition(design))
    require(reopened == design) { "Design changed on reopen." }
    val spec = requireNotNull(design.form) { "Missing form design." }
    val trial = CatalogScenario(reopened, spec)
    when (name) {
        "period" -> trial.period()
        "expense", "donations" -> trial.amounts(name == "expense")
        "habit" -> trial.habits()
        "inventory", "pottery", "invoice" -> trial.products(name)
        "loan" -> trial.loan()
        "notes" -> trial.notes()
        "calendar", "rehearsals" -> trial.calendar()
        "packing" -> trial.packages()
        "pomodoro", "sprints" -> trial.timer(name == "sprints")
        "calculator" -> trial.keypad()
        else -> throw IllegalArgumentException("Unknown scenario $name.")
    }
}

private class CatalogScenario(private val design: Definition, private val spec: FormSpec) {
    private val today = LocalDate.of(2024, 2, 29)
    private val texts = design.fields.filter { it.type == ArgumentType.TEXT }.map { it.name }
    private val date = design.fields.firstOrNull { it.type == ArgumentType.DATE }?.name
    private var app = SavedApp(1, 1, design, AppData())
    private val rows get() = app.data.records

    // Keep incidental inputs fixed. Two purchases or events on one day must both fit.
    private val defaults = design.fields.associate { field ->
        field.name to when (field.type) {
            ArgumentType.TEXT -> "Sample"
            ArgumentType.DATE -> today.toString()
            else -> "2"
        }
    }

    private fun text(otherThan: String? = null) =
        requireNotNull(texts.firstOrNull { it != otherThan }) { "Missing independent text field." }

    private fun group() = requireNotNull(spec.group?.takeIf { it in texts }) { "Missing text grouping." }

    private fun metric(op: String, accepts: (List<String>) -> Boolean = { true }) =
        requireNotNull(spec.metrics.firstOrNull { it.op == op && accepts(it.args) }) { "Missing $op with the required inputs." }

    private fun value(metric: Metric, entries: List<Record> = rows) =
        metricValue(metric, entries, today, app.data.budget)

    private fun write(action: String, args: Record) {
        val result = executeAction(app, AppCall(app.id, app.revision, action, args))
        require(result.writes) { "$action did not write." }
        val stored = result.data.copy(records = decodeRecords(encodeRecords(result.data.records)))
        app = app.copy(data = validateData(design, stored))
        require(app.data == result.data) { "Records changed after $action and reopen." }
    }

    private fun add(vararg fields: Pair<String, String>) = write("insert", defaults + fields)

    private fun target(index: Int) = rows[index].mapKeys { "old." + it.key } + ("position" to (index + 1).toString())

    private fun rejects(reason: String, operation: () -> Unit) {
        try {
            operation()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw IllegalArgumentException(reason)
    }

    fun period() {
        val forecast = metric("forecast")
        val start = forecast.args.single()
        add(start to "2024-01-29")
        require(value(forecast) == "Need two dates") { "Estimated from one date." }
        add(start to "2024-01-01")
        add(start to "2024-02-28")
        require(value(forecast) == "2024-03-28") { "Wrong next start for 28 and 30 day gaps." }
        val shown = formRows(rows, "", date).map { it.value[start] }
        require(shown == listOf("2024-02-28", "2024-01-29", "2024-01-01")) { "Starts out of order." }
        rejects("Duplicate start accepted.") { add(start to "2024-01-29") }
        rejects("Impossible start accepted.") { add(start to "2024-02-30") }
    }

    fun amounts(expenses: Boolean) {
        val key = group()
        val left = if (expenses) metric("remaining") else null
        val sum = metric("sum") { it.single() !in spec.whole && (left == null || it.single() == left.args.last()) }
        val amount = sum.args.single()
        val budget = left?.args?.first()
        if (budget != null) {
            require(amount != budget) { "Budget and payment need separate inputs." }
            write("setBudget", mapOf(budget to "100"))
            require(app.data.budget == "100.00") { "Budget did not persist." }
        }
        fun pay(person: String, amountText: String) {
            val args = defaults + mapOf(key to person, amount to amountText)
            write("insert", if (budget == null) args else args + (budget to "100"))
        }
        pay("North", "10.25")
        pay("East", "4")
        pay("North", "2.50")
        val totals = rows.groupedByField(key).associate { it.first()[key] to value(sum, it) }
        require(totals == mapOf("North" to "12.75", "East" to "4.00")) { "Wrong group totals." }
        if (left != null) {
            require(value(sum) == "16.75" && value(left) == "83.25") { "Wrong spending or remaining budget." }
            rejects("Negative expense accepted.") { pay("South", "-1") }
        } else rejects("Zero donation accepted.") { pay("South", "0") }
    }

    fun habits() {
        val habit = group()
        val streak = metric("streak")
        val day = streak.args.single()
        fun mark(label: String, ago: Long) = add(habit to label, day to today.minusDays(ago).toString())
        mark("Walk", 1)
        mark("Read", 2)
        mark("Walk", 0)
        mark("Read", 0)
        val counts = rows.groupedByField(habit).associate { it.first()[habit] to value(streak, it) }
        require(counts == mapOf("Walk" to "2", "Read" to "1")) { "Incorrect per-habit streaks." }
        rejects("Duplicate habit mark accepted.") { mark("Walk", 0) }
    }

    fun products(name: String) {
        val product = metric("product") { args ->
            args.distinct().size == 2 && when (name) {
                "inventory" -> spec.adjust in args
                "pottery" -> args.any { it in spec.whole }
                else -> true
            }
        }
        val units = if (name == "inventory") requireNotNull(spec.adjust) { "Missing stock adjustments." }
            else product.args.firstOrNull { it in spec.whole } ?: product.args.first()
        val price = product.args.first { it != units }
        val customer = if (name == "invoice") {
            require("customer" in texts && spec.pdf == "customer") { "The PDF must be keyed by customer." }
            require(units == "quantity" && price == "unit_price") { "Use quantity times unit price." }
            "customer"
        } else null
        val item = text(customer)
        add(item to "Tea", units to "2", price to "3.25")
        add(item to "Cup", units to "4", price to "1.50")
        require(value(product) == "12.50") { "Incorrect total value." }
        when (name) {
            "inventory" -> {
                write("receive", target(1) + ("units" to "2"))
                require(value(product) == "15.50") { "Receipt did not adjust the chosen item." }
                write("sell", target(1) + ("units" to "6"))
                require(rows.map { it[units] } == listOf("2.00", "0.00") && value(product) == "6.50") {
                    "Cannot sell exactly the remaining units."
                }
                rejects("Oversale accepted.") { write("sell", target(1) + ("units" to "1")) }
            }
            "pottery" -> rejects("Fractional pieces accepted.") {
                add(item to "Jar", units to "1.5", price to "1.25")
            }
            "invoice" -> {
                require(item == "description") { "Missing invoice description." }
                add("customer" to "sample", item to "Tea", units to "1", price to "9.00")
                val invoice = pdfContents(design, rows, "Sample")
                require(invoice.total == "12.50" && invoice.lines.size == 2 &&
                    "Tea" in invoice.lines[0] && "6.50" in invoice.lines[0] &&
                    "Cup" in invoice.lines[1] && "6.00" in invoice.lines[1]) { "PDF details or totals missing." }
                require(invoice.lines.none { "9.00" in it } &&
                    pdfContents(design, rows, "sample").total == "9.00") { "Wrong customer invoice." }
            }
        }
    }

    fun loan() {
        val payment = metric("payment") { it.distinct().size == 3 }
        val interest = metric("interest") { it == payment.args }
        val (principal, rate, months) = payment.args
        fun terms(percent: String, term: String) = add(principal to "12000", rate to percent, months to term)
        terms("6.5", "24")
        require(value(payment) == "534.56" && value(interest) == "829.32") { "Wrong loan totals." }
        terms("0", "24")
        require(value(payment) == "500.00" && value(interest) == "0.00") { "Zero interest failed." }
        rejects("Zero months accepted.") { terms("5", "0") }
    }

    fun notes() {
        val title = text()
        val body = text(title)
        add(title to "Orchard", body to "Apples")
        add(title to "Market", body to "Rice")
        fun find(query: String) = formRows(rows, query, date).map { it.value[title] }
        require(find("rCh") == listOf("Orchard") && find("IcE") == listOf("Market")) { "Note search failed." }
        write("update", target(1) + rows[1] + (body to "Flour"))
        write("delete", target(0))
        require(rows.size == 1 && find("lou") == listOf("Market") && find("rice").isEmpty()) { "Note edits lost." }
    }

    fun calendar() {
        require(spec.mode == "calendar") { "Missing month view." }
        val day = requireNotNull(date) { "Missing calendar date." }
        val event = text()
        add(day to "2024-02-29", event to "Hamlet")
        add(day to "2024-03-29", event to "Hamlet")
        add(day to "2024-02-29", event to "Macbeth")
        fun selected() = formRows(rows, "", day, today).map { it.value.getValue(event) }
        require(selected().sorted() == listOf("Hamlet", "Macbeth")) { "Wrong events on a shared day." }
        write("delete", target(2))
        require(selected() == listOf("Hamlet") && rows.size == 2) { "Deleting one event changed another." }
    }

    fun packages() {
        val day = requireNotNull(date) { "Missing shipping date." }
        val tracking = requireNotNull(spec.unique.singleOrNull()?.takeIf { it in texts }) { "Need a unique text identifier." }
        add(tracking to "PK001", day to today.toString())
        add(tracking to "PK002", day to today.toString())
        require(value(metric("count")) == "2") { "Incorrect package count." }
        rejects("Tracking ID reusable on another date.") { add(tracking to "PK001", day to "2024-03-01") }
    }

    fun timer(sprints: Boolean) {
        require(spec.mode == "timer") { "Missing timer." }
        val work = spec.workSeconds
        val rest = spec.breakSeconds
        require(!sprints || (work == 45 && rest == 15)) { "Intervals must start at 45 and 15 seconds." }
        val timer = IntervalTimer(work, rest)
        val paused = timer.start(0).pause(500)
        require(paused.reading(8500) == TimerReading("Work", work)) { "Paused clock advanced." }
        val resumed = paused.start(8500)
        val boundary = 8000L + work * 1000L
        require(resumed.reading(boundary) == TimerReading("Break", rest) &&
            resumed.reading(boundary + rest * 1000L) == TimerReading("Work", work) &&
            resumed.reset() == timer) { "Timer phase or reset failed." }
    }

    fun keypad() {
        require(spec.mode == "keypad") { "Missing keypad." }
        fun type(keys: String) = keys.fold(KeypadState()) { state, c -> state.press(c.toString()) }
        require(type("6.5+2-1*4/2=").display == "15") { "Chained arithmetic failed." }
        val error = type("4/0=")
        require(error.error != null && error.press("Clear") == KeypadState()) { "Cannot clear division error." }
    }
}
