package dev.andromancer.launcher

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal data class RecordField(val name: String, val type: ArgumentType)
internal typealias Record = Map<String, String>

internal const val MAX_FIELDS = 6
private val fieldName = Regex("[a-z][a-z0-9_]{0,23}")
private val decimal = Regex("""(?:0|[1-9][0-9]{0,8})(?:\.[0-9]{1,2})?""")
private val date = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

internal fun recordActions(fields: List<RecordField>, cycle: Boolean = false): List<ActionSpec> {
    require(fields.size in 1..MAX_FIELDS && fields.distinctBy { it.name }.size == fields.size) {
        "Use one to six distinct fields."
    }
    require(!cycle || isPeriodTracker(fields)) { "Invalid period tracker fields." }
    val filters = buildMap {
        for ((name, type) in fields) {
            require(fieldName.matches(name) && type != ArgumentType.POSITION) { "Invalid record field." }
            put("eq.$name", type)
            if (type == ArgumentType.DATE) {
                put("from.$name", type)
                put("to.$name", type)
            }
        }
    }
    return buildList {
        add(ActionSpec("insert", true, fields.associate { it.name to it.type }))
        add(ActionSpec("query", false, optional = filters))
        add(ActionSpec("count", false, optional = filters))
        if (fields.any { it.type == ArgumentType.DECIMAL }) {
            add(ActionSpec("sum", false, mapOf("field" to ArgumentType.TEXT), filters))
        }
        if (cycle) add(ActionSpec("remove_start", true, mapOf(PERIOD_START to ArgumentType.DATE)))
    }
}

internal fun recordDefinition(title: String, vararg fields: Pair<String, ArgumentType>): Definition {
    val schema = fields.map { RecordField(it.first, it.second) }
    return Definition("records", title, "comfortable", recordActions(schema).map { it.name }, schema)
}

internal fun RecordField.normalize(value: String): String {
    require(value.length <= MAX_ITEM_LENGTH) { "Check the length of $name." }
    return when (type) {
        ArgumentType.TEXT -> value.trim().also {
            require(it.isDisplayText(MAX_ITEM_LENGTH)) { "Enter $name on one line." }
        }
        ArgumentType.DECIMAL -> {
            require(decimal.matches(value)) { "Use a non-negative $name with up to 9 digits and 2 decimal places." }
            BigDecimal(value).setScale(2).toPlainString()
        }
        ArgumentType.DATE -> {
            val valid = date.matches(value) && try {
                LocalDate.parse(value).year > 0
            } catch (_: DateTimeParseException) {
                false
            }
            require(valid) { "Enter a valid $name in YYYY-MM-DD format." }
            value
        }
        ArgumentType.POSITION -> throw IllegalArgumentException("Invalid record field.")
    }
}

internal fun normalizeRecord(fields: List<RecordField>, row: Record): Record {
    require(row.size == fields.size && fields.all { it.name in row }) { "Check the record fields." }
    return fields.associate { it.name to it.normalize(row.getValue(it.name)) }
}

internal fun validateRecords(fields: List<RecordField>, records: List<Record>): List<Record> {
    require(records.size <= MAX_ITEMS && (fields.isNotEmpty() || records.isEmpty())) { "Invalid record count." }
    return records.map { row ->
        normalizeRecord(fields, row).also { require(it == row) { "Invalid stored record." } }
    }
}

/** One filter contract for open form previews and database reads. */
internal fun normalizeFilters(fields: List<RecordField>, filters: Record): Record {
    val allowed = recordActions(fields).single { it.name == "query" }
    allowed.checkArguments(filters)
    val criteria = filters.mapValues { (key, value) ->
        fields.single { it.name == key.substringAfter('.') }.normalize(value)
    }
    for ((name, _) in fields) {
        val start = criteria["from.$name"]
        val end = criteria["to.$name"]
        require(start == null || end == null || start <= end) { "The start date must come first." }
    }
    return criteria
}

internal fun filterRecords(fields: List<RecordField>, records: List<Record>, filters: Record): List<Record> {
    val criteria = normalizeFilters(fields, filters)
    return records.filter { row ->
        criteria.all { (key, value) ->
            val actual = row.getValue(key.substringAfter('.'))
            when (key.substringBefore('.')) {
                "from" -> actual >= value
                "to" -> actual <= value
                else -> actual.equals(value, ignoreCase = true)
            }
        }
    }
}

internal fun total(records: List<Record>, field: String): String =
    records.fold(BigDecimal.ZERO.setScale(2)) { sum, row -> sum + BigDecimal(row.getValue(field)) }.toPlainString()

internal fun executeRecords(
    fields: List<RecordField>, data: AppData, spec: ActionSpec, args: Record,
    cycle: Boolean = false,
): Execution {
    require(!cycle || isPeriodTracker(fields)) { "Invalid period tracker fields." }
    if (spec.name == "insert") {
        require(data.records.size < MAX_ITEMS) { "This tracker is full." }
        val row = normalizeRecord(fields, args)
        if (cycle) {
            require(LocalDate.parse(row.getValue(PERIOD_START)) <= LocalDate.now()) {
                "Enter a period start on or before today."
            }
            require(row !in data.records) { "This period start is already logged." }
        }
        return Execution(data.copy(records = data.records + listOf(row)), ActionResult.Rows(listOf(row)), true)
    }
    if (cycle && spec.name == "remove_start") {
        val row = normalizeRecord(fields, args)
        require(data.records.count { it == row } == 1) { "Select one logged period start to remove." }
        return Execution(data.copy(records = data.records - row), ActionResult.Rows(listOf(row)), true)
    }
    val rows = filterRecords(fields, data.records, args - "field")
    val result = when (spec.name) {
        "count" -> ActionResult.Count(rows.size)
        "sum" -> {
            val name = args.getValue("field")
            require(fields.any { it.name == name && it.type == ArgumentType.DECIMAL }) {
                "Choose a decimal field to total."
            }
            ActionResult.Sum(name, total(rows, name))
        }
        "query" -> ActionResult.Rows(rows)
        else -> throw IllegalArgumentException("Unsupported query.")
    }
    return Execution(data, result, false)
}

internal fun encodeRecords(records: List<Record>): String {
    val output = StringWriter()
    JsonWriter(output).use { writer ->
        writer.beginArray()
        for (row in records) {
            writer.beginObject()
            row.forEach { (key, value) -> writer.name(key).value(value) }
            writer.endObject()
        }
        writer.endArray()
    }
    return output.toString()
}

// Stored rows have only string values. Reject duplicate keys and implicit JSON coercion.
internal fun decodeRecords(raw: String): List<Record> = try {
    readRows(raw)
} catch (_: IOException) {
    throw IllegalArgumentException("Invalid saved record data.")
} catch (_: IllegalStateException) {
    throw IllegalArgumentException("Invalid saved record data.")
}

private fun readRows(raw: String): List<Record> = JsonReader(StringReader(raw)).use { reader ->
    reader.strictness = Strictness.STRICT
    reader.beginArray()
    val records = mutableListOf<Record>()
    while (reader.hasNext()) {
        require(records.size < MAX_ITEMS)
        reader.beginObject()
        val row = mutableMapOf<String, String>()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(row.size < MAX_FIELDS && name !in row && reader.peek() == JsonToken.STRING)
            row[name] = reader.nextString()
        }
        reader.endObject()
        records.add(row)
    }
    reader.endArray()
    require(reader.peek() == JsonToken.END_DOCUMENT)
    records
}
