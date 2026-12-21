package dev.andromancer.launcher

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.math.RoundingMode

internal class RecordScope(val condition: String, val bindings: Array<String>)

internal fun RecordColumns.scope(id: Long, filters: Record): RecordScope {
    val conditions = mutableListOf("app_id = ?")
    val values = mutableListOf(id.toString())
    for ((key, value) in normalizeFilters(fields, filters)) {
        val name = key.substringAfter('.')
        val field = fields.single { it.name == name }
        val operation = when (key.substringBefore('.')) {
            "eq" -> " = ?"
            "from" -> " >= ?"
            "to" -> " <= ?"
            else -> error("Invalid filter")
        }
        val column = if (field.type == ArgumentType.TEXT) this.key(name) else column(name, field.type)
        conditions.add(column + operation)
        values.add(when (field.type) {
            ArgumentType.TEXT -> equalKey(value)
            ArgumentType.DATE -> value
            ArgumentType.DECIMAL -> hundredths(value).toString()
            ArgumentType.POSITION -> error("Invalid field type")
        })
    }
    return RecordScope(conditions.joinToString(" AND "), values.toTypedArray())
}

/**
 * Decimal fields are integer hundredths. Their largest product exceeds a signed
 * 64-bit integer. Split at 10^6 so even 10,000 low parts sum to less than 10^16.
 * SQLite can then use integer arithmetic throughout, with one final rounding.
 */
internal class SqlMeasure(columns: RecordColumns, private val metric: Metric) {
    val projection: String

    init {
        validateMetric(metric, columns.fields)
        fun number(i: Int) = columns.column(metric.args[i], ArgumentType.DECIMAL)
        projection = when (metric.op) {
            "count" -> "COUNT(*)"
            "sum" -> {
                val n = number(0)
                "COUNT(*), COUNT($n), SUM($n)"
            }
            "product" -> {
                val a = number(0)
                val b = number(1)
                """COUNT(*), COUNT(CASE WHEN $a IS NOT NULL AND $b IS NOT NULL THEN 1 END),
                   SUM(($a / 1000000) * ($b / 1000000)),
                   SUM(($a / 1000000) * ($b % 1000000) + ($a % 1000000) * ($b / 1000000)),
                   SUM(($a % 1000000) * ($b % 1000000))"""
            }
            else -> throw IllegalArgumentException("Unsupported calculation.")
        }
    }

    fun read(cursor: Cursor, offset: Int = 0): SqlTotal {
        fun integer(index: Int): Long {
            require(cursor.getType(offset + index) == Cursor.FIELD_TYPE_INTEGER) { "Invalid saved amount." }
            return cursor.getLong(offset + index)
        }
        val count = integer(0)
        require(count in 0..MAX_STORED_ROWS.toLong()) { "Invalid record count." }
        if (count == 0L || metric.op == "count") return SqlTotal(count.toInt(), null)
        require(integer(1) == count) { "Incomplete saved amount." }
        val value = if (metric.op == "sum") BigDecimal.valueOf(integer(2), 2)
        else (BigDecimal.valueOf(integer(2)).movePointRight(12) +
            BigDecimal.valueOf(integer(3)).movePointRight(6) + BigDecimal.valueOf(integer(4))).movePointLeft(4)
        return SqlTotal(count.toInt(), value)
    }
}

internal data class SqlTotal(val entries: Int, val exact: BigDecimal?) {
    fun result() = Aggregate(entries, when {
        entries == 0 -> null
        exact == null -> entries.toString()
        else -> exact.setScale(2, RoundingMode.HALF_UP).toPlainString()
    })
}

internal fun SQLiteDatabase.aggregateRecords(
    source: SavedDesign, metric: Metric, filters: Record = emptyMap(),
): Aggregate {
    val columns = RecordColumns(source.definition.fields)
    val measure = SqlMeasure(columns, metric)
    val scope = columns.scope(source.id, filters)
    return rawQuery("SELECT " + measure.projection + " FROM record_rows WHERE " +
        scope.condition, scope.bindings).use { rows ->
        check(rows.moveToFirst())
        measure.read(rows).result()
    }
}

internal val recordReads = setOf("query", "count", "sum", "total", "summary")

/** Summaries and filtered totals use all matching entries, independently of any browser cursor. */
internal fun SQLiteDatabase.readAction(source: SavedDesign, call: AppCall): ActionResult {
    val action = source.checkedAction(call)
    require(!action.writes)
    val definition = source.definition
    val fields = definition.fields
    val args = call.arguments
    val count = FormCatalog.metric("count", emptyList())
    fun sum(field: String) = FormCatalog.metric("sum", listOf(field))
    fun amount(metric: Metric, filters: Record = emptyMap()) =
        aggregateRecords(source, metric, filters).value ?: "0.00"
    return when (action.name) {
        "query" -> {
            val rows = readRecords(source.id, fields, args)
            require(rows.size <= MAX_ITEMS) { "Too many results. Use filters or browse the tracker." }
            ActionResult.Rows(validateRecords(fields, rows))
        }
        "count" -> ActionResult.Count(aggregateRecords(source, count, args).entries)
        "sum", "total" -> {
            val name = args.getValue("field")
            require(name != definition.form?.budgetField && RecordField(name, ArgumentType.DECIMAL) in fields) {
                "Choose a numeric entry field."
            }
            ActionResult.Sum(name, amount(sum(name), args - "field"))
        }
        "summary" -> {
            val spec = requireNotNull(definition.form)
            invoiceIssue(definition)?.let { throw IllegalArgumentException(it) }
            val values = storedMetrics(source, savedBudget(source.id))
            val lines = mutableListOf("Entries · " + recordCount(source.id))
            for (metric in spec.metrics) {
                if (metric.op == "count") continue
                if (metric.op == "streak" && spec.group != null) {
                    val page = groupPage(source, 0, lookAhead = true)
                    require(page.size <= RECORD_PAGE_SIZE) {
                        "Open the app to browse all streaks by group."
                    }
                    val index = spec.metrics.filter { it.op in setOf("count", "sum", "product", "streak") }.indexOf(metric)
                    for ((name, amounts) in page) lines.add(name + " · " + amounts[index].removePrefix(metric.label + " "))
                } else lines.add(metric.label + " · " + values.getValue(metric))
            }
            ActionResult.Items(lines)
        }
        else -> error("Invalid read action")
    }
}
