package dev.andromancer.launcher

internal data class FormProposal(val design: Definition, val changes: List<String>)

private data class Binding(val op: String, val args: List<String>) {
    override fun toString() = op + args.joinToString(",", "(", ")")
}

private class FormDraft(val request: String, private val parts: List<String>) {
    private val intent = FormRequest(request)
    private fun mentions(vararg terms: String) = intent.mentions(*terms)
    private val fields = linkedMapOf<String, FieldKind>()
    private val metrics = formFunctions(parts[3], 4).map { Binding(it.first, it.second) }.toMutableList()
    private val rules = formFunctions(parts[4], 6).map { Binding(it.first, it.second) }.toMutableList()
    private val changes = mutableListOf<String>()
    private var mode = parts[1]
    private val text get() = fields.filterValues { it == FieldKind.TEXT }.keys
    private val date get() = fields.filterValues { it == FieldKind.DATE }.keys.singleOrNull()
    private val explicitUnique = mentions("unique", "duplicates", "duplicate", "once", "single") ||
        Regex("""\b(one|1) (entry|event|item|expense) (per|a|each)\b""", RegexOption.IGNORE_CASE).containsMatchIn(request)

    init {
        for (entry in parts[2].split(',')) {
            val pair = entry.split(':')
            require(pair.size == 2 && pair[0] !in fields && pair[0] != "position") { "Use distinct field names." }
            fields[pair[0]] = requireNotNull(FormCatalog.fieldKinds[pair[1]]) { "Unknown field type." }
        }
        recordActions(fields.map { RecordField(it.key, it.value.type) })
        for (call in metrics) {
            require(FormCatalog.calculation(call.op).inputs.size == call.args.size) { "Check calculation arguments." }
        }
        for (rule in rules) {
            val sizes = requireNotNull(FormCatalog.rules[rule.op]) { "Unknown rule." }
            require(rule.args.size in sizes && rule.args.distinct().size == rule.args.size) { "Check rule arguments." }
        }
    }

    private fun rule(op: String) = rules.singleOrNull { it.op == op }
    private fun addRule(op: String, vararg args: String) {
        if (rules.none { it.op == op }) rules += Binding(op, args.toList())
    }

    private fun budget() {
        val pair = metrics.singleOrNull { it.op == "remaining" }?.args ?: return
        val (budget, amount) = pair
        if (budget == amount || fields[amount] != FieldKind.DECIMAL || !mentions("budget")) return
        // Resolve only the explicitly referenced cap. Never guess a missing amount.
        if (budget !in fields && budget in setOf("budget", "cap", "limit") && fields.size < MAX_FIELDS) {
            fields[budget] = FieldKind.DECIMAL
            changes += "Added a decimal $budget field for the remaining balance."
        }
        if (mentions("category", "categories") && "category" in text && rule("group") == null) {
            addRule("group", "category")
            changes += "Grouped spending by category."
        }
        if (mentions("expenses", "expense", "spending") && !explicitUnique) {
            val unique = rule("unique")
            if (unique != null && "category" in unique.args && unique.args.all { it == "category" || it == date }) {
                rules.remove(unique)
                changes += "Allowed repeat purchases in the same category."
            }
        }
    }

    private fun stock() {
        if (!mentions("sell", "receive") || !mentions("stock", "inventory")) return
        val units = fields.filterValues { it == FieldKind.WHOLE }.keys.singleOrNull() ?: return
        val price = fields.filterValues { it == FieldKind.DECIMAL }.keys.singleOrNull() ?: return
        if (units !in setOf("stock", "qty", "quantity", "units", "units_on_hand", "on_hand") ||
            price !in setOf("price", "unit_price", "cost", "unit_cost")) return
        if (mentions("unique")) {
            val key = text.singleOrNull(intent::protects) ?: text.singleOrNull()
            require(key != null) { "Use a text field for the unique stock identifier." }
            requireIdentity(listOf(key), "Required a distinct $key for each stock item.")
        }
        if (rule("adjust") == null && mentions("sell") && mentions("receive")) {
            addRule("adjust", units)
            changes += "Enabled receiving and selling $units."
        }
        if (mentions("value") && metrics.none { it.op == "product" }) {
            metrics += Binding("product", listOf(units, price))
            changes += "Calculated total stock value from $units and $price."
        }
        if (rule("adjust")?.args == listOf(units) && !mentions("positive", "minimum") &&
            rules.remove(Binding("positive", listOf(units)))) {
            changes += "Allowed stock to reach zero. Negative stock is blocked."
        }
    }

    private fun dates() {
        val day = date ?: return
        if (mentions("calendar") && (text.isNotEmpty() || intent.oncePerDay)) {
            if (mode != "calendar") {
                mode = "calendar"
                changes += "Enabled the month view."
            }
            if ((!explicitUnique || intent.manyPerDay) && !intent.oncePerDay &&
                rules.remove(Binding("unique", listOf(day)))) {
                changes += "Allowed multiple entries on the same day."
            }
            if (intent.oneEntryPerDay(text)) {
                val key = rule("unique")
                if (key != null && day in key.args && key.args.size > 1) rules.remove(key)
                requireIdentity(listOf(day), "Allowed only one entry on each date.")
            } else if (intent.oncePerDay && text.size == 1) {
                val name = text.single()
                requireIdentity(listOf(name, day), "Allowed each $name once per day.")
            }
        }
        if (metrics.any { it.op == "streak" && it.args == listOf(day) } && rule("group") == null) {
            val key = rule("unique")?.args.orEmpty()
            val name = key.singleOrNull { it in text }
            if (name != null && day in key) {
                addRule("group", name)
                changes += "Calculated a separate streak per $name."
            }
        }
        if (rules.remove(Binding("positive", listOf(day)))) {
            changes += "Applied date validation to $day in place of a numeric rule."
        }
    }

    private fun requireIdentity(names: List<String>, message: String) {
        val old = rule("unique")
        if (old?.args?.toSet() == names.toSet()) return
        require(old == null || names.containsAll(old.args)) { "Check which fields should identify each entry." }
        if (old != null) rules.remove(old)
        addRule("unique", *names.toTypedArray())
        changes += message
    }

    private fun allowRepeat(key: String) {
        val old = rule("unique") ?: return
        if (key !in old.args || old.args.any { it != key && it != date }) return
        require(!intent.protects(key) && !intent.oncePerDay) { "Clarify which entries may repeat for $key." }
        rules.remove(old)
        changes += "Allowed more than one entry for the same $key."
    }

    private fun totals() {
        if (!intent.totals || !intent.money || intent.invoice || mentions("stock", "inventory", "budget", "loan")) return
        val target = intent.groupedField(text)
        val scoped = intent.scopedIdentifier(text)
        require(!intent.asksForGroups || target != null) { "Use a text field named for the requested group." }
        if (scoped != null) requireIdentity(scoped, "Checked ${scoped.last()} within each ${scoped.first()}.")
        if (target == null && scoped == null) return
        val amounts = fields.filterValues { it == FieldKind.DECIMAL }.keys
        require(amounts.size == 1) { "Use one decimal amount field for the requested totals." }
        val amount = amounts.single()
        if (metrics.none { it.op == "sum" }) {
            metrics += Binding("sum", listOf(amount))
            changes += "Added the total for $amount."
        }
        require(metrics.singleOrNull { it.op == "sum" }?.args == listOf(amount)) { "Use sum($amount) for the total." }
        if (intent.rejectZero && rules.none { it == Binding("positive", listOf(amount)) }) {
            rules += Binding("positive", listOf(amount))
            changes += "Required a positive $amount."
        }
        if (target == null) return
        if (rule("group") == null) {
            addRule("group", target)
            changes += "Grouped totals by $target."
        }
        require(rule("group")?.args == listOf(target)) { "Group the totals by $target." }
        if (intent.repeats) allowRepeat(target)
    }

    private fun invoice() {
        if (!intent.invoice || !mentions("pdf", "pdfs")) return
        val columns = invoiceColumns(fields.map { RecordField(it.key, it.value.type) }) ?: return
        val (customer, quantity, price) = columns
        val product = Binding("product", listOf(quantity, price))
        require(rule("adjust") == null) { "A PDF invoice must not change inventory." }
        // Only resolve a named derived total if both input roles are known. Unknown
        // references and unrelated operations still go through strict validation.
        if (metrics.all { it.op in setOf("count", "sum", "product") }) {
            val totals = metrics.filter {
                it.op == "sum" && it.args.single() in setOf("line_total", "subtotal", "total", "grand_total") &&
                    it.args.single() !in fields
            }
            if (totals.isNotEmpty()) {
                metrics.removeAll(totals)
                changes += "Calculated invoice totals from $quantity and $price."
            }
            if (metrics.none { it.op == "product" }) {
                metrics += product
                if (totals.isEmpty()) changes += "Added line and grand totals from $quantity and $price."
            }
            if (!intent.matches("""\b(?:sum|total) (?:of )?(?:unit prices|prices|rates)\b""") &&
                metrics.remove(Binding("sum", listOf(price)))) {
                changes += "Removed the separate sum of unit prices."
            }
        }
        if (rule("pdf") == null) {
            addRule("pdf", customer)
            changes += "Enabled a private PDF per $customer."
        }
        if (rule("group") == null) {
            addRule("group", customer)
            changes += "Showed each $customer subtotal."
        }
        if (intent.repeats || mentions("lines", "items", "jobs")) allowRepeat(customer)
    }

    fun compile(): FormProposal {
        budget()
        stock()
        dates()
        invoice()
        totals()
        val line = listOf(parts[0], mode, fields.entries.joinToString(",") { it.key + ":" + it.value.wire },
            metrics.joinToString(" ").ifEmpty { "-" }, rules.joinToString(" ").ifEmpty { "-" }).joinToString("|")
        return FormProposal(checkFormRequest(request, line), changes.toList())
    }
}

// Normalization is confined to new model proposals. Storage, manual input and restores stay strict.
internal fun compileForm(request: String, raw: String): FormProposal {
    require(raw.length in 1..512) { "Return one short design line." }
    val parts = raw.split('|')
    val component = FormCatalog.components[parts.getOrNull(1)]
    val result = if (parts.size == 5 && component?.fieldsRequired == true) {
        FormDraft(request, parts).compile()
    } else {
        val design = checkFormRequest(request, raw)
        val spec = requireNotNull(design.form)
        val times = if (component == FormComponent.TIMER) requestedIntervals(request) else null
        if (times != null && times != (spec.workSeconds to spec.breakSeconds)) {
            val (work, rest) = times
            val line = "${design.title}|timer|$work,$rest"
            FormProposal(checkFormRequest(request, line), listOf("Set work to $work seconds and rest to $rest seconds."))
        } else FormProposal(design, emptyList())
    }
    probeFormBehavior(request, result.design)
    return result
}

private val safeDraft = Regex("[a-zA-Z0-9_\\- |():,']{1,512}")

internal fun correctionMessage(request: String, raw: String, issue: String): String {
    val detail = issue.take(180).replace("<|", "").replace("|>", "")
    val previous = if (safeDraft.matches(raw)) "\nPrevious design: $raw" else ""
    return formMessage(request) + previous + "\nRewrite once. Validation failed. $detail"
}

internal suspend fun proposeCheckedForm(request: String, generate: suspend (String) -> String): FormProposal {
    val first = generate(formMessage(request))
    return try {
        compileForm(request, first)
    } catch (bad: IllegalArgumentException) {
        val message = correctionMessage(request, first, bad.message ?: "Check the fields and rules.")
        compileForm(request, generate(message))
    }
}
