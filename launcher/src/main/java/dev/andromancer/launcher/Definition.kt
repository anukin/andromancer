package dev.andromancer.launcher

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter

/** V1 counters and lists, V2 trackers, V3 forms and tools, V4 appointments, V5 linked records, V6 three screens.
 * V7 rules, V8 links, V9 dashboards, V10 automation, V11 computed pricing.
 * The host owns app identity, revisions and data. */
internal data class Definition(
    val kind: String,
    val title: String,
    val layout: String,
    val actions: List<String>,
    val fields: List<RecordField> = emptyList(),
    val form: FormSpec? = null,
    val appointments: AppointmentSpec? = null,
    val linked: LinkedSpec? = null,
)

internal data class AppData(
    val count: Int = 0,
    val items: List<String> = emptyList(),
    val records: List<Record> = emptyList(),
    val budget: String? = null,
)

internal const val MAX_ITEMS = 100
internal const val MAX_ITEM_LENGTH = 120
internal const val MAX_COUNT = 999_999

private const val INVALID = "Invalid app definition. Try a counter, list or tracker."
private const val MIGRATION = "This change needs a data migration. Your app is unchanged."
private const val INVALID_DATA = "The saved data does not fit this app."

internal fun String.isDisplayText(limit: Int): Boolean =
    length in 1..limit && isNotBlank() && this == trim() && codePoints().noneMatch {
        Character.isISOControl(it) || it in 0xd800..0xdfff || it in 0x2028..0x202e || it in 0x2066..0x2069
    }

internal fun validateDefinition(definition: Definition, previous: Definition? = null): Definition {
    require(definition.title.isDisplayText(48)) { "Use a title of 1 to 48 characters on one line." }
    require(definition.layout == "comfortable" || definition.layout == "compact") { INVALID }
    if (definition.kind == "linked") {
        val spec = requireNotNull(definition.linked) { INVALID }.checked()
        require(definition.actions.isEmpty() && definition.fields.isEmpty() && definition.form == null &&
            definition.appointments == null) { INVALID }
        require(previous == null || previous.kind == "linked" && previous.linked == spec) { MIGRATION }
        return definition.copy(actions = emptyList(), fields = emptyList(), linked = spec)
    }
    require(definition.linked == null && previous?.linked == null) { MIGRATION }
    if (definition.kind == BOOK_KIND) {
        val spec = requireNotNull(definition.appointments) { INVALID }
        require(definition.actions.isEmpty() && definition.form == null && definition.fields.isEmpty()) { INVALID }
        require(previous == null || previous.appointments?.let {
            it.type == spec.type && it.opens == spec.opens && it.closes == spec.closes
        } == true) { MIGRATION }
        return definition.copy(actions = emptyList(), fields = emptyList())
    }
    require(definition.appointments == null && previous?.appointments == null) { MIGRATION }
    if (definition.kind == "form") {
        require(previous == null || (previous.kind == "form" && previous.fields == definition.fields &&
            previous.form == definition.form)) { MIGRATION }
        return checkForm(definition)
    }
    require(definition.form == null) { INVALID }
    require(definition.actions.size in 1..4) { INVALID }
    val actions = definition.actions.toList()
    val fields = definition.fields.toList()
    require(definition.kind == "records" || fields.isEmpty()) { INVALID }
    val supported = when (definition.kind) {
        "counter" -> actions == listOf("increment") || actions == listOf("increment", "undo")
        "list" -> actions == listOf("append") || actions == listOf("append", "remove")
        "records" -> actions == recordActions(fields, cycle = isPeriodTracker(definition)).map { it.name }
        else -> false
    }
    require(supported) { "Unsupported app type or action. Try a counter, list or tracker." }
    require(previous == null || (definition.kind == previous.kind && fields == previous.fields &&
        isPeriodTracker(definition) == isPeriodTracker(previous))) { MIGRATION }
    return definition.copy(actions = actions, fields = fields)
}

private fun JsonWriter.recordFields(label: String, fields: List<RecordField>) {
    name(label).beginArray()
    for (field in fields) {
        beginObject()
        name("name").value(field.name)
        name("type").value(field.type.name.lowercase())
        endObject()
    }
    endArray()
}

internal fun encodeDefinition(definition: Definition): String {
    val checked = validateDefinition(definition)
    val output = StringWriter()
    JsonWriter(output).use { writer ->
        writer.beginObject()
        checked.linked?.let { spec ->
            writer.name("version").value(spec.wireVersion.toLong())
            writer.name("title").value(checked.title)
            writer.name("layout").value(checked.layout)
            writer.name("parents").value(spec.parents)
            writer.recordFields("parentFields", spec.parentFields)
            writer.name("children").value(spec.children)
            writer.recordFields("childFields", spec.childFields)
            writer.name("formula").value(spec.formula.orEmpty())
            spec.details?.let { details ->
                writer.name("details").value(details.label)
                writer.recordFields("detailFields", details.fields)
                writer.name("detailFormula").value(details.formula.orEmpty())
            }
            spec.rule?.let { writer.name("rule").value(it.code()) }
            spec.details?.rule?.let { writer.name("detailRule").value(it.code()) }
            spec.reference?.let { writer.name("reference").value(it) }
            spec.rollup?.let { writer.name("rollup").value(it.code()) }
            if (spec.charts.isNotEmpty()) {
                writer.name("charts").beginArray()
                spec.charts.forEach { writer.value(it.code()) }
                writer.endArray()
            }
            spec.automation?.let { writer.name("automation").value(it.code()) }
            if (spec.related.isNotEmpty()) {
                writer.name("related").beginArray()
                for (screen in spec.related) {
                    writer.beginObject()
                    writer.name("label").value(screen.label)
                    writer.name("owner").value(screen.owner.toLong())
                    writer.recordFields("fields", screen.fields)
                    writer.name("formula").value(screen.formula.orEmpty())
                    writer.endObject()
                }
                writer.endArray()
            }
            if (spec.presentation.isNotEmpty()) writer.name("presentation").value(spec.presentation.layoutCode())
            writer.name("permissions").beginArray().endArray()
            writer.endObject()
            return@use
        }
        if (checked.appointments != null) {
            writer.name("version").value(4L)
            writer.name("book").value(checked.appointments.code())
            writer.name("title").value(checked.title)
            writer.name("layout").value(checked.layout)
            writer.name("permissions").beginArray().endArray()
            writer.endObject()
            return@use
        }
        if (checked.kind == "form") {
            writer.name("version").value(3L)
            writer.name("form").value(formLine(checked))
            writer.name("layout").value(checked.layout)
            writer.name("permissions").beginArray().endArray()
            writer.endObject()
            return@use
        }
        writer.name("version").value(if (checked.kind == "records") 2L else 1L)
        writer.name("kind").value(checked.kind)
        writer.name("title").value(checked.title)
        writer.name("layout").value(checked.layout)
        writer.name("actions").beginArray()
        checked.actions.forEach { writer.value(it) }
        writer.endArray()
        if (checked.kind == "records") writer.recordFields("fields", checked.fields)
        writer.name("permissions").beginArray().endArray()
        writer.endObject()
    }
    return output.toString().also {
        require(it.length <= 4096) { "This design is too large to save. Shorten the names or calculations." }
    }
}

private fun JsonReader.stringField(): String {
    require(peek() == JsonToken.STRING) { INVALID }
    return nextString()
}

private fun JsonReader.recordFields(): List<RecordField> {
    val schema = mutableListOf<RecordField>()
    beginArray()
    while (hasNext()) {
        require(schema.size < MAX_FIELDS) { INVALID }
        beginObject()
        val fieldSpec = mutableMapOf<String, String>()
        while (hasNext()) {
            val key = nextName()
            require(key in setOf("name", "type") && key !in fieldSpec) { INVALID }
            fieldSpec[key] = stringField()
        }
        endObject()
        val name = requireNotNull(fieldSpec["name"]) { INVALID }
        val type = when (fieldSpec["type"]) {
            "text" -> ArgumentType.TEXT
            "decimal" -> ArgumentType.DECIMAL
            "date" -> ArgumentType.DATE
            else -> throw IllegalArgumentException(INVALID)
        }
        schema += RecordField(name, type)
    }
    endArray()
    return schema
}

// Read the exact shape only. Tree deserializers may silently collapse duplicate keys.
internal fun parseDefinition(raw: String): Definition {
    require(raw.length in 1..4096 && raw.first() != '\uFEFF') { INVALID }
    try {
        JsonReader(StringReader(raw)).use { reader ->
            reader.strictness = Strictness.STRICT
            val fields = mutableSetOf<String>()
            val schema = mutableListOf<RecordField>()
            var parents = ""
            var children = ""
            var parentFields = emptyList<RecordField>()
            var childFields = emptyList<RecordField>()
            var formula = ""
            var details = ""
            var detailFields = emptyList<RecordField>()
            var detailFormula = ""
            var rule: LinkedRule? = null
            var detailRule: LinkedRule? = null
            var reference: String? = null
            var rollup: LinkedRollup? = null
            val charts = mutableListOf<LinkedChart>()
            val related = mutableListOf<RelatedScreen>()
            var presentation = emptyList<ScreenLayout>()
            var automation: LinkedAutomation? = null
            var version = ""
            var form = ""
            var book = ""
            var kind = ""
            var title = ""
            var layout = ""
            val actions = mutableListOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field)) { INVALID }
                when (field) {
                    "version" -> {
                        require(reader.peek() == JsonToken.NUMBER) { INVALID }
                        version = reader.nextString()
                    }
                    "fields" -> schema += reader.recordFields()
                    "parents" -> parents = reader.stringField()
                    "children" -> children = reader.stringField()
                    "parentFields" -> parentFields = reader.recordFields()
                    "childFields" -> childFields = reader.recordFields()
                    "formula" -> formula = reader.stringField()
                    "details" -> details = reader.stringField()
                    "detailFields" -> detailFields = reader.recordFields()
                    "detailFormula" -> detailFormula = reader.stringField()
                    "rule" -> rule = LinkedRule.parse(reader.stringField())
                    "detailRule" -> detailRule = LinkedRule.parse(reader.stringField())
                    "reference" -> reference = reader.stringField()
                    "rollup" -> rollup = LinkedRollup.parse(reader.stringField())
                    "automation" -> automation = LinkedAutomation.parse(reader.stringField())
                    "presentation" -> presentation = parsePresentation(reader.stringField())
                    "related" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(related.size < MAX_RELATED_SCREENS) { INVALID }
                            reader.beginObject()
                            require(reader.nextName() == "label") { INVALID }
                            val name = reader.stringField()
                            require(reader.nextName() == "owner" && reader.peek() == JsonToken.NUMBER) { INVALID }
                            val owner = reader.nextString()
                            require(owner.length == 1 && owner.single() in '0'..'4') { INVALID }
                            require(reader.nextName() == "fields") { INVALID }
                            val entries = reader.recordFields()
                            require(reader.nextName() == "formula") { INVALID }
                            val total = reader.stringField().ifEmpty { null }
                            reader.endObject()
                            related += RelatedScreen(name, owner.toInt(), entries, total)
                        }
                        reader.endArray()
                        require(related.isNotEmpty()) { INVALID }
                    }
                    "charts" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(charts.size < MAX_LINKED_CHARTS) { INVALID }
                            charts += LinkedChart.parse(reader.stringField())
                        }
                        reader.endArray()
                        require(charts.isNotEmpty()) { INVALID }
                    }
                    "form" -> form = reader.stringField()
                    "book" -> book = reader.stringField()
                    "kind" -> kind = reader.stringField()
                    "title" -> title = reader.stringField()
                    "layout" -> layout = reader.stringField()
                    "actions" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(actions.size < 4) { INVALID }
                            actions += reader.stringField()
                        }
                        reader.endArray()
                    }
                    "permissions" -> {
                        reader.beginArray()
                        require(!reader.hasNext()) { "Generated apps cannot request permissions." }
                        reader.endArray()
                    }
                    else -> throw IllegalArgumentException(INVALID)
                }
            }
            reader.endObject()
            val linkedKeys = setOf("parents", "parentFields", "children", "childFields", "formula")
            val detailKeys = setOf("details", "detailFields", "detailFormula")
            val options = fields.intersect(setOf("rule", "detailRule", "reference", "rollup", "charts", "automation", "related", "presentation"))
            if (version in setOf("5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15")) {
                val expected = linkedKeys + setOf("version", "title", "layout", "permissions") + options
                val nested = if ("details" in fields) {
                    require(fields == expected + detailKeys) { INVALID }
                    LinkedDetails(details, detailFields, detailFormula.ifEmpty { null }, detailRule)
                } else {
                    require(fields == expected && detailRule == null) { INVALID }
                    null
                }
                require(reader.peek() == JsonToken.END_DOCUMENT) { INVALID }
                val spec = LinkedSpec(parents, parentFields, children, childFields, formula.ifEmpty { null },
                    nested, rule, reference, rollup, charts, automation, related, presentation)
                require(spec.wireVersion.toString() == version) { INVALID }
                return validateDefinition(Definition("linked", title, layout, emptyList(), linked = spec))
            }
            require(options.isEmpty() && fields.none { it in linkedKeys || it in detailKeys }) { INVALID }
            if (version == "4") {
                require(fields == setOf("version", "book", "title", "layout", "permissions") &&
                    reader.peek() == JsonToken.END_DOCUMENT) { INVALID }
                return validateDefinition(Definition(BOOK_KIND, title, layout, emptyList(),
                    appointments = AppointmentSpec.parse(book)))
            }
            require("book" !in fields) { INVALID }
            if (version == "3") {
                require(fields == setOf("version", "form", "layout", "permissions") &&
                    reader.peek() == JsonToken.END_DOCUMENT) { INVALID }
                return validateDefinition(parseForm(form).copy(layout = layout))
            }
            require("form" !in fields) { INVALID }
            val records = kind == "records"
            require(if (records) version == "2" && fields.size == 7
                else version == "1" && "fields" !in fields && fields.size == 6) { INVALID }
            require(reader.peek() == JsonToken.END_DOCUMENT) { INVALID }
            return validateDefinition(Definition(kind, title, layout, actions, schema))
        }
    } catch (_: IOException) {
        throw IllegalArgumentException(INVALID)
    } catch (_: IllegalStateException) {
        throw IllegalArgumentException(INVALID)
    }
}

internal fun validateData(definition: Definition, data: AppData): AppData {
    val checked = validateDefinition(definition)
    require(data.items.size <= MAX_ITEMS && data.count in 0..MAX_COUNT) { INVALID_DATA }
    require(checked.kind == "counter" || data.count == 0) { INVALID_DATA }
    require(checked.kind == "list" || data.items.isEmpty()) { INVALID_DATA }
    val items = data.items.toList()
    require(items.all { it.isDisplayText(MAX_ITEM_LENGTH) }) { INVALID_DATA }
    val records = validateRecords(checked.fields, data.records)
    val field = checked.form?.budgetField
    require(data.budget == null || field != null) { INVALID_DATA }
    // Legacy forms stored the current budget only in the latest entry.
    val budget = data.budget ?: field?.let { records.lastOrNull()?.getValue(it) }
    checked.form?.let { validateFormRows(it, records, budget) }
    return data.copy(items = items, records = records, budget = budget)
}

/** Every event is a single bounded operation on the current app's data. */
internal fun applyAction(
    definition: Definition,
    data: AppData,
    action: String,
    value: String = "",
): AppData {
    val checked = validateDefinition(definition)
    val current = validateData(checked, data)
    require(checked.kind != "records" && action in checked.actions && (action == "append" || value.isEmpty())) {
        "That action is unavailable."
    }
    return when (action) {
        "increment" -> {
            require(current.count < MAX_COUNT) { "The counter has reached its limit." }
            current.copy(count = current.count + 1)
        }
        "undo" -> current.copy(count = (current.count - 1).coerceAtLeast(0))
        "append" -> {
            require(current.items.size < MAX_ITEMS) { "The list is full." }
            require(value.length <= MAX_ITEM_LENGTH && value.trim().isDisplayText(MAX_ITEM_LENGTH)) {
                "Enter an item of 1 to 120 characters on one line."
            }
            current.copy(items = current.items + value.trim())
        }
        else -> throw IllegalArgumentException("That action is unavailable.")
    }
}

private val promptPrefix = Regex("""^(?:(?:can|could|would) you )?(?:please,? )?""")
private val createPrefix = Regex("""^(?:make|create|build|generate) (?:me )?(?:an? )?""")
private val conversion = Regex(
    """^(?:convert|turn|change|make) (?:(?:it|(?:this|the)(?: app| list| counter)?) )?(?:(?:into|to) )?(?:an? )?"""
)
private val undoRequest = Regex(
    """(?:(?:add|enable|include) )?(?:an? (?:button to )?)?undo(?: button| the last (?:lap|increment))?"""
)
private val layoutRequest = Regex(
    """(?:(?:make|change|switch|use) (?:it |this |the list |the layout |the app )?(?:to )?(?:a )?)?(?:more )?(compact|comfortable)(?: layout)?"""
)

// A date log supports marking starts and estimating the next one. Other capabilities
// (for example notifications or medical advice) must not be silently discarded.
private val cycleRequest = Regex(
    """(?:period|menstrual cycle|cycle) tracker(?: app)?""" +
        """(?:(?: with (?:the )?ability to| that (?:can|lets me)| to| where i can)?""" +
        """ (?:log|mark|record|track) (?:my |a |the )?(?:periods?|period starts?|start dates?)""" +
        """(?: and (?:then )?(?:estimate|predict|calculate) (?:my |the )?next (?:period|start|one|oeriod)(?: date)?(?: based on that)?)?)?"""
)

private val namedApp = Regex("""([a-z][a-z0-9-]*(?: [a-z][a-z0-9-]*){0,2}) (list|counter)""")

internal fun expenseTracker() = recordDefinition("Expense Tracker",
    "amount" to ArgumentType.DECIMAL, "category" to ArgumentType.TEXT, "date" to ArgumentType.DATE)

private fun createDefinition(text: String): Definition = when (text) {
    "counter", "simple counter" -> Definition("counter", "Counter", "comfortable", listOf("increment"))
    "lap counter", "counter for laps", "counter for laps at the pool", "lap counter for the pool" ->
        Definition("counter", "Lap Counter", "comfortable", listOf("increment"))
    "expense tracker", "spending tracker", "expense log" -> expenseTracker()
    "reading log", "reading tracker" -> recordDefinition("Reading Log",
        "book" to ArgumentType.TEXT, "date" to ArgumentType.DATE)
    "list", "simple list" -> Definition("list", "List", "comfortable", listOf("append"))
    "shopping list" -> Definition("list", "Shopping List", "comfortable", listOf("append"))
    "grocery list" -> Definition("list", "Grocery List", "comfortable", listOf("append"))
    "todo list", "to-do list", "to do list" -> Definition("list", "To-do List", "comfortable", listOf("append"))
    else -> if (cycleRequest.matches(text)) periodTracker() else {
        val named = namedApp.matchEntire(text)
        val unsupported = "I can make a named list or counter, an expense or period tracker, or a reading log."
        require(named != null && named.groupValues[1].split(' ').none {
            it in setOf("no", "not", "never", "and", "or", "then", "without", "with", "make", "create", "build", "generate")
        }) { unsupported }
        val title = text.split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
        createDefinition(named.groupValues[2]).copy(title = title)
    }
}

/** A small, deterministic grammar for offline use. Unsupported requests do not partially apply. */
internal fun localDefinition(request: String, previous: Definition? = null): Definition {
    require(request.length in 1..512) { "Enter a request of 1 to 512 characters." }
    if (previous?.appointments != null) return editAppointments(validateDefinition(previous), request)
    if (previous == null) linkedRequest(request)?.let { return it }
    if (previous == null && isBookingRequest(request)) return appointmentDefinition(request)
    val text = request.lowercase().trim().replace(Regex("""\s+"""), " ")
        .trimEnd('.', '?', '!').removeSuffix(" please").replaceFirst(promptPrefix, "")
    val proposed = if (previous == null) {
        createDefinition(text.replaceFirst(createPrefix, ""))
    } else {
        val current = validateDefinition(previous)
        val layout = layoutRequest.matchEntire(text)
        when {
            layout != null -> current.copy(layout = layout.groupValues[1])
            current.kind == "counter" && undoRequest.matches(text) ->
                current.copy(actions = listOf("increment", "undo"))
            current.kind == "list" && text in setOf("add remove buttons", "enable removal") ->
                current.copy(actions = listOf("append", "remove"))
            conversion.containsMatchIn(text) -> {
                val target = createDefinition(text.replaceFirst(conversion, ""))
                if (target.kind == current.kind && target.fields == current.fields &&
                    isPeriodTracker(target) == isPeriodTracker(current)) current else target
            }
            else -> throw IllegalArgumentException("Try “Make it compact” or add Undo to a counter.")
        }
    }
    return validateDefinition(proposed, previous)
}
