package dev.andromancer.launcher

import java.time.LocalDate

/** Frozen M4.7 examples. Bind roles by input labels before inspecting any generated rule or formula. */
internal fun verifyBusinessScenario(name: String, design: Definition) {
    val reopened = parseDefinition(encodeDefinition(design))
    require(reopened == design) { "The saved design changed on reopen." }
    val trial = BusinessScenario(reopened, requireNotNull(reopened.form) { "Missing custom design." })
    when (name) {
        "lessons" -> trial.lessons()
        "receipts" -> trial.receipts()
        "printshop" -> trial.printshop()
        "hardware" -> trial.hardware()
        "deliveries" -> trial.deliveries()
        "kiln" -> trial.kiln()
        else -> throw IllegalArgumentException("Unknown business scenario $name.")
    }
}

private class BusinessScenario(private val design: Definition, private val spec: FormSpec) {
    private var app = SavedApp(1, 1, design, AppData())
    private val rows get() = app.data.records
    private val defaults = design.fields.associate { field ->
        field.name to when (field.type) {
            ArgumentType.TEXT -> "Example"
            ArgumentType.DATE -> "2026-03-03"
            else -> "11"
        }
    }

    private fun field(type: ArgumentType, vararg names: String): String {
        val candidates = design.fields.filter { it.type == type }
        for (name in names) {
            candidates.firstOrNull { it.name.replace("_", "") == name }?.let { return it.name }
        }
        throw IllegalArgumentException("Missing ${names.first()} input of type $type.")
    }

    private fun text(vararg names: String) = field(ArgumentType.TEXT, *names)
    private fun number(vararg names: String) = field(ArgumentType.DECIMAL, *names)

    private fun metric(op: String, vararg inputs: String) = requireNotNull(spec.metrics.firstOrNull {
        it.op == op && it.args.sorted() == inputs.sorted()
    }) { "Missing $op on ${inputs.joinToString()}." }

    private fun write(action: String, args: Record) {
        val result = executeAction(app, AppCall(app.id, app.revision, action, args))
        require(result.writes) { "No write for $action." }
        val data = result.data.copy(records = decodeRecords(encodeRecords(result.data.records)))
        app = app.copy(data = validateData(design, data))
        require(app.data == result.data) { "Data changed on reopen after $action." }
    }

    // Only a rejection by the action itself counts. A later assertion or reload error cannot pass this check.
    private fun reject(action: String, args: Record, reason: String) {
        val before = encodeRecords(rows)
        try {
            executeAction(app, AppCall(app.id, app.revision, action, args))
        } catch (_: IllegalArgumentException) {
            require(encodeRecords(rows) == before) { "Rejected $action changed the stored rows." }
            return
        }
        throw IllegalArgumentException(reason)
    }

    private fun target(index: Int): Record {
        require(index in rows.indices) { "Missing stored entry ${index + 1}." }
        return rows[index].mapKeys { "old." + it.key } + ("position" to (index + 1).toString())
    }

    private fun edit(index: Int, change: Pair<String, String>) = target(index) + rows[index] + change

    fun lessons() {
        val student = text("student", "studentname", "pupil", "name", "client")
        val date = field(ArgumentType.DATE, "lessondate", "date", "day", "lessonday")
        val fee = number("fee", "lessonfee", "fees", "amount", "payment", "price", "paid", "amountpaid", "cost")
        val sum = metric("sum", fee)
        fun lesson(who: String, paid: String) =
            defaults + mapOf(student to who, date to "2026-03-03", fee to paid)
        fun totals(ada: String, overall: String) {
            val groups = spec.breakdown(rows)
            require(rows.size == 3 && metricValue(sum, rows) == overall) { "Wrong overall lesson fees." }
            require(groups.keys == setOf("Ada", "Bo") && "${sum.label} $ada" in groups.getValue("Ada") &&
                "${sum.label} 0.65" in groups.getValue("Bo")) { "Wrong lesson fees by student." }
        }
        write("insert", lesson("Ada", "12.35"))
        write("insert", lesson("Ada", "12.35"))
        write("insert", lesson("Bo", "0.65"))
        totals("24.70", "25.35")
        reject("insert", lesson("Jan", "0"), "Accepted a zero fee.")
        write("update", edit(0, fee to "13.00"))
        totals("25.35", "26.00")
    }

    fun receipts() {
        val supplier = text("supplier", "suppliername", "wholesaler", "vendor", "vendorname", "merchant")
        val receipt = text("receiptnumber", "receiptno", "receiptid", "receipt", "receiptnum", "number",
            "receiptcode", "reference", "ref")
        val amount = number("amount", "receiptamount", "spent", "cost", "total", "price")
        val sum = metric("sum", amount)
        fun row(who: String, id: String, paid: String) =
            defaults + mapOf(supplier to who, receipt to id, amount to paid)
        val expected = listOf(row("Fern", "A17", "4.05"), row("Fern", "A18", "2.15"), row("Moss", "A17", "3.80"))
        expected.forEach { write("insert", it) }
        reject("insert", row("Fern", "A17", "50.00"), "Accepted an existing supplier and receipt pair.")
        reject("update", edit(1, receipt to "A17"), "Edited a receipt onto another receipt's number.")
        require(rows == expected.map { normalizeRecord(design.fields, it) } && metricValue(sum, rows) == "10.00") {
            "Receipt records or spending total changed."
        }
    }

    fun printshop() {
        val customer = text("customer", "customername", "client", "clientname", "recipient")
        val job = text("description", "jobdescription", "job", "jobname", "printjob", "item", "itemdescription",
            "service", "jobdesc", "desc")
        val copies = number("copies", "numberofcopies", "numcopies", "copycount", "quantity", "qty", "units")
        val price = number("pricepercopy", "unitprice", "copyprice", "price", "costpercopy", "unitcost", "rate")
        require(spec.pdf == customer) { "PDF recipient must be the customer." }
        metric("product", copies, price)
        fun order(who: String, what: String, count: String, cost: String) =
            defaults + mapOf(customer to who, job to what, copies to count, price to cost)
        write("insert", order("Reed", "Flyers", "3", "1.25"))
        write("insert", order("Lane", "Posters", "4", "6.00"))
        write("insert", order("Reed", "Cards", "2", "2.10"))
        reject("insert", order("Quill", "Covers", "1.5", "0.95"), "Accepted a fractional copy.")

        fun bill(who: String, total: String, items: Map<String, String>, forbidden: List<String>) {
            val pdf = pdfContents(design, rows, who)
            require(pdf.customer == who && pdf.total == total && pdf.lines.size == items.size) {
                "Wrong customer, line count or amount due for $who."
            }
            for ((item, amount) in items) {
                require(pdf.lines.count { item in it && it.substringAfterLast("Line total").trim() == amount } == 1) {
                    "Expected $item with line total $amount on the PDF for $who."
                }
            }
            val contents = listOf(pdf.customer, pdf.total) + pdf.lines
            require(forbidden.none { value -> contents.any { value in it } }) { "Another order leaked into $who's PDF." }
        }
        bill("Reed", "7.95", mapOf("Flyers" to "3.75", "Cards" to "4.20"),
            listOf("Lane", "Posters", "6.00", "24.00", "31.95"))
        bill("Lane", "24.00", mapOf("Posters" to "24.00"),
            listOf("Reed", "Flyers", "Cards", "1.25", "2.10", "3.75", "4.20", "7.95", "31.95"))
    }

    fun hardware() {
        val code = text("partcode", "partid", "partnumber", "part", "code", "sku", "itemcode")
        val units = number("units", "onhand", "unitsonhand", "stock", "quantity", "qty", "quantityonhand", "count")
        val cost = number("unitcost", "cost", "price", "unitprice", "costperunit")
        val value = metric("product", units, cost)
        require(spec.adjust == units && units in spec.whole) { "Adjustments must use the whole unit count." }
        fun part(id: String, count: String, price: String) =
            defaults + mapOf(code to id, units to count, cost to price)
        write("insert", part("P4", "3", "2.75"))
        write("insert", part("Q7", "2", "1.10"))
        require(rows.size == 2 && metricValue(value, rows) == "10.45") { "Wrong opening stock value." }
        val other = rows[1].toMap()
        reject("insert", part("P4", "1", "5.00"), "Accepted a duplicate part code.")
        write("sell", target(0) + ("units" to "3"))
        require(rows.size == 2 && rows[0][code] == "P4" && rows[0][units] == "0.00" &&
            rows[1] == other && metricValue(value, rows) == "2.20") {
            "Selling out a part changed the wrong stock or value."
        }
        reject("sell", target(0) + ("units" to "1"), "Allowed an oversale.")
        reject("receive", target(0) + ("units" to "0.5"), "Accepted half a unit.")
        write("receive", target(0) + ("units" to "2"))
        require(rows.size == 2 && rows[0][code] == "P4" && rows[0][units] == "2.00" &&
            rows[1] == other && metricValue(value, rows) == "7.70") {
            "Restocking P4 changed Q7 or produced the wrong value."
        }
    }

    fun deliveries() {
        require(spec.mode == "calendar") { "Missing monthly dispatch calendar." }
        val driver = text("driver", "drivername", "name", "courier")
        val date = field(ArgumentType.DATE, "deliverydate", "date", "day", "dispatchdate", "deliveryday")
        fun booking(who: String, day: String) = defaults + mapOf(driver to who, date to day)
        write("insert", booking("Robin", "2028-02-29"))
        write("insert", booking("Ash", "2028-02-29"))
        write("insert", booking("Robin", "2028-03-01"))
        reject("insert", booking("Robin", "2028-02-29"), "Double-booked Robin.")
        reject("insert", booking("Kit", "2028-02-30"), "Accepted an impossible delivery date.")
        reject("update", edit(1, driver to "Robin"), "An edit double-booked Robin.")
        fun drivers(day: String) = formRows(rows, "", date, LocalDate.parse(day)).map { it.value.getValue(driver) }
        require(rows.size == 3 && drivers("2028-02-29").sorted() == listOf("Ash", "Robin") &&
            drivers("2028-03-01") == listOf("Robin")) { "Wrong drivers on the February or March calendar." }
    }

    fun kiln() {
        require(spec.mode == "timer") { "Missing interval timer." }
        val timer = IntervalTimer(spec.workSeconds, spec.breakSeconds)
        val run = timer.start(0)
        require(timer.ready && run.reading(0) == TimerReading("Work", 135) &&
            run.reading(134_000) == TimerReading("Work", 1) && run.reading(135_000) == TimerReading("Break", 45)) {
            "Expected 135 seconds of polishing followed by 45 seconds of cooling."
        }
        val paused = run.pause(145_000)
        require(!paused.running && paused.reading(175_000) == TimerReading("Break", 35)) { "Pause lost time." }
        val resumed = paused.start(175_000)
        require(resumed.reading(210_000) == TimerReading("Work", 135)) { "Polishing did not restart on schedule." }
        val reset = resumed.pause(225_000).reset()
        require(reset.ready && !reset.running && reset.reading(225_000) == TimerReading("Work", 135)) {
            "Reset did not return to the idle polishing timer."
        }
    }
}
