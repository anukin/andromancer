package dev.andromancer.launcher

/** A closed set of operations. The model proposes references, never executable code or SQL. */
internal data class FormSpec(
    val mode: String,
    val metrics: List<Metric> = emptyList(),
    val whole: List<String> = emptyList(),
    val positive: List<String> = emptyList(),
    val unique: List<String> = emptyList(),
    val group: String? = null,
    val adjust: String? = null,
    val pdf: String? = null,
    val workSeconds: Int = 1500,
    val breakSeconds: Int = 300,
) {
    val budgetField: String? get() = metrics.singleOrNull { it.op == "remaining" }?.args?.first()
}

private const val BAD_FORM = "Check the form format, field names and rules."
private val functionSyntax = Regex("""([a-zA-Z]+)\(([a-z0-9_,]*)\)""")

internal fun formFunctions(text: String, max: Int): List<Pair<String, List<String>>> {
    if (text == "-") return emptyList()
    val tokens = text.split(' ')
    require(tokens.size in 1..max && tokens.distinct().size == tokens.size) { BAD_FORM }
    return tokens.map {
        val (name, args) = requireNotNull(functionSyntax.matchEntire(it)) { BAD_FORM }.destructured
        name to if (args.isEmpty()) emptyList() else args.split(',')
    }
}

internal fun parseForm(raw: String): Definition {
    require(raw.length in 1..512) { BAD_FORM }
    val parts = raw.split('|')
    require(parts.size >= 2) { "This request needs a different design." }
    val title = parts[0].trim()
    require(Regex("[A-Za-z][A-Za-z0-9 '-]{0,47}").matches(title) && !title.equals("Title", true)) {
        "Use a descriptive name instead of Title."
    }
    val mode = requireNotNull(FormCatalog.components[parts[1]]) { BAD_FORM }.wire
    val layout = if (mode == "compact") "compact" else "comfortable"
    val fields = mutableListOf<RecordField>()
    val spec = when (mode) {
        "keypad" -> {
            require(parts.size == 2) { BAD_FORM }
            FormSpec(mode)
        }
        "timer" -> {
            require(parts.size == 3) { BAD_FORM }
            val seconds = parts[2].split(',').map { it.toIntOrNull() ?: 0 }
            require(seconds.size == 2 && seconds.all { it in 1..86400 }) { "Use two durations of 1 to 86400 seconds." }
            FormSpec(mode, workSeconds = seconds[0], breakSeconds = seconds[1])
        }
        "log", "calendar", "compact" -> {
            require(parts.size == 5) { BAD_FORM }
            val whole = mutableListOf<String>()
            for (entry in parts[2].split(',')) {
                val pair = entry.split(':')
                require(pair.size == 2 && pair[0] != "position") { BAD_FORM }
                val kind = requireNotNull(FormCatalog.fieldKinds[pair[1]]) { BAD_FORM }
                if (kind == FieldKind.WHOLE) whole.add(pair[0])
                fields += RecordField(pair[0], kind.type)
            }
            recordActions(fields) // shared field name, type and count limits
            require(mode != "calendar" || fields.count { it.type == ArgumentType.DATE } == 1) {
                "Use exactly one date field in calendar mode."
            }
            val metrics = formFunctions(parts[3], 4).map { (op, args) ->
                FormCatalog.metric(op, args).also { validateMetric(it, fields) }
            }
            require(metrics.count { it.op == "remaining" } <= 1) { "Use one overall budget per form." }
            val rules = formFunctions(parts[4], 6)
            for ((op, args) in rules) {
                require(op in FormCatalog.rules &&
                    (op == "positive" || rules.count { it.first == op } == 1)) {
                    "Use one group, adjust, unique or pdf rule at most."
                }
                require(args.size in FormCatalog.rules.getValue(op) && args.distinct().size == args.size) { BAD_FORM }
                require(args.all { ref -> fields.any { it.name == ref } }) {
                    "Every rule must refer to an existing field."
                }
            }
            fun rule(name: String) = rules.firstOrNull { it.first == name }?.second.orEmpty()
            val positive = rules.filter { it.first == "positive" }.map { it.second.single() }
            require(positive.all { RecordField(it, ArgumentType.DECIMAL) in fields }) {
                "Only numbers can use positive. Remove it from date or text fields."
            }
            val adjust = rule("adjust").singleOrNull()
            require(adjust == null || (adjust in whole && adjust !in positive)) {
                "Adjust needs a whole field allowing zero. Remove positive from stock."
            }
            val pdf = rule("pdf").singleOrNull()
            require(pdf == null || (RecordField(pdf, ArgumentType.TEXT) in fields && metrics.count { it.op == "product" } == 1)) {
                "PDF needs a customer text field and one product calculation."
            }
            FormSpec(if (mode == "calendar") mode else "log", metrics, whole.toList(), positive,
                rule("unique"), rule("group").singleOrNull(), adjust, pdf)
        }
        else -> throw IllegalArgumentException(BAD_FORM)
    }
    return Definition("form", title, layout, formActions(fields, spec).map { it.name }, fields.toList(), spec)
}

internal fun formLine(definition: Definition): String {
    val spec = requireNotNull(definition.form) { BAD_FORM }
    val mode = if (spec.mode == "log" && definition.layout == "compact") "compact" else spec.mode
    val first = definition.title + "|" + mode
    if (mode == "keypad") return first
    if (mode == "timer") return "$first|" + spec.workSeconds + "," + spec.breakSeconds
    val fields = definition.fields.joinToString(",") {
        it.name + ":" + if (it.name in spec.whole) "whole" else it.type.name.lowercase()
    }
    val calculations = spec.metrics.joinToString(" ") { it.op + it.args.joinToString(",", "(", ")") }
    val rules = buildList {
        spec.group?.let { add("group($it)") }
        spec.adjust?.let { add("adjust($it)") }
        if (spec.unique.isNotEmpty()) add(spec.unique.joinToString(",", "unique(", ")"))
        spec.positive.forEach { add("positive($it)") }
        spec.pdf?.let { add("pdf($it)") }
    }.joinToString(" ")
    return listOf(first, fields, calculations.ifEmpty { "-" }, rules.ifEmpty { "-" }).joinToString("|")
}

internal fun checkForm(definition: Definition): Definition {
    val parsed = parseForm(formLine(definition)).copy(layout = definition.layout)
    require(parsed == definition) { BAD_FORM }
    return parsed
}
