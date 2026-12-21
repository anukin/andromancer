package dev.andromancer.launcher

internal data class FormOrder(val name: String, val fields: List<String>, val columns: Int?)

internal data class LayoutRequest(val order: List<String>?, val forms: List<FormOrder>) {
    fun resolve(spec: LinkedSpec): List<ScreenLayout> {
        val names = spec.listNames()
        fun screen(name: String) = requireNotNull(names.entries.singleOrNull { it.value.equals(name, true) }) {
            "Choose an existing screen. This app has " + names.values.joinToString() + "."
        }.key
        val panels = spec.screens().associateBy { it.screen }
        val sequence = order?.map(::screen) ?: panels.keys.toList()
        require(sequence.sorted() == names.keys.toList()) { "Include every screen once in the screen order." }
        val changes = forms.associateBy { screen(it.name) }
        require(changes.size == forms.size) { "Give one layout instruction per screen." }
        return sequence.map { id ->
            val panel = panels.getValue(id)
            val form = changes[id] ?: return@map panel
            val schema = spec.screenFields(id)
            val first = form.fields.map { label ->
                val index = schema.indexOfFirst { it.name == label.replace(' ', '_') }
                require(index >= 0) { "Choose a field on ${names.getValue(id)}. Try " + schema.joinToString { it.name } + "." }
                index
            }
            require(first.distinct().size == first.size) { "List each field once." }
            panel.copy(fields = first + panel.fields.filterNot { it in first }, columns = form.columns ?: panel.columns)
        }
    }
}

private const val LAYOUT_HINT = "Use a separate sentence like “Screen order: Jobs, Clients.” or “On Jobs show status, date in two columns.”"
private val orderClause = Regex("""screen order *: *(.+)""")
private val formClause = Regex("""on ([a-z][a-z0-9 -]{0,31}?) (?:use (one column|two columns)|show (.+?)(?: first)?(?: in (one column|two columns))?)""")
private val layoutCue = Regex("""\bscreen order *:|^on [a-z][a-z0-9 -]{0,31}? (?:use .*columns?\b|show .+(?: first|,.*)$)|\b(?:use|in|with) (?:one|two|three|four|[0-9]+) columns?\b""")
private val layoutStart = Regex("""^(?:screen order\b|on [a-z][a-z0-9 -]{0,31}? (?:show|use) )""", RegexOption.IGNORE_CASE)

private fun layoutNames(raw: String): List<String> = raw.split(',').map { it.trim() }.also { parts ->
    require(parts.size <= 6 && parts.all { it.matches(Regex("[a-z][a-z0-9_ -]{0,31}")) }) { LAYOUT_HINT }
}

/** Extract only complete presentation clauses. They cannot introduce a price or a new list. */
internal fun splitBusinessLayout(message: String): Pair<String, LayoutRequest?> {
    var screens: List<String>? = null
    val forms = mutableListOf<FormOrder>()
    val remaining = mutableListOf<String>()
    for (sentence in message.split(Regex("""(?<=[.!?;]) +"""))) {
        val clause = sentence.removeSuffix(".").removeSuffix(";").lowercase()
        val order = orderClause.matchEntire(clause)
        val form = formClause.matchEntire(clause)
        when {
            order != null -> {
                require(screens == null) { "Give the screen order once." }
                screens = layoutNames(order.groupValues[1])
            }
            form != null -> {
                val (name, use, fields, width) = form.destructured
                val columns = when (use.ifEmpty { width }) {
                    "one column" -> 1
                    "two columns" -> 2
                    else -> null
                }
                forms += FormOrder(name, if (fields.isEmpty()) emptyList() else layoutNames(fields), columns)
            }
            else -> {
                require(!layoutCue.containsMatchIn(clause)) { LAYOUT_HINT }
                remaining += sentence
            }
        }
    }
    if (screens == null && forms.isEmpty()) return message to null
    require(forms.size <= 6 && forms.distinctBy { it.name }.size == forms.size) { "Give one layout instruction per screen." }
    return remaining.joinToString(" ") to LayoutRequest(screens, forms)
}

internal fun LinkedSpec.layoutRequest(command: String): LinkedEdit.Layout? {
    if (command.removeSuffix(".").equals("Reset layout", true)) return LinkedEdit.Layout(emptyList())
    if (!layoutStart.containsMatchIn(command)) return null
    val (rest, request) = splitBusinessLayout(command)
    require(rest.isBlank() && request != null) { LAYOUT_HINT }
    return LinkedEdit.Layout(request.resolve(this))
}
