package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

/** Only the caller holding a consumed, re-bound permit reaches these projections. */
internal fun SQLiteDatabase.readReport(query: RecordQuery): Aggregate {
    val definition = query.source.definition
    val columns = RecordColumns(definition.fields)
    val measure = query.intent.measure
    val scope = columns.scope(query.source.id, query.filters())
    val day = query.dateField?.let { columns.column(it, ArgumentType.DATE) }

    if (measure == QuestionMeasure.CYCLE_LENGTH) {
        // Return only the number of starts and span. Individual dates stay inside SQLite.
        val field = requireNotNull(day)
        val sql = """SELECT COUNT(DISTINCT $field),
            CAST(julianday(MAX($field)) - julianday(MIN($field)) AS INTEGER)
            FROM record_rows WHERE """ + scope.condition
        return rawQuery(sql, scope.bindings).use {
            check(it.moveToFirst())
            val starts = it.getInt(0)
            require(starts in 0..MAX_STORED_ROWS)
            if (starts < 2) Aggregate(starts, null)
            else {
                val gaps = starts - 1
                val days = (it.getLong(1) + gaps / 2) / gaps
                Aggregate(starts, days.toString())
            }
        }
    }

    val metric = SqlMeasure(columns, query.metric)
    val customer = definition.form?.pdf?.let { columns.column(it, ArgumentType.TEXT) }
    val (label, date, order) = when (measure) {
        QuestionMeasure.MONTHLY_BILLING, QuestionMeasure.COMPARE_EXPENSES ->
            Triple("substr(" + requireNotNull(day) + ", 1, 7)", "NULL", "bucket")
        QuestionMeasure.TOP_CUSTOMER -> Triple(requireNotNull(customer), "NULL", "bucket")
        QuestionMeasure.UNPAID -> Triple(requireNotNull(customer), requireNotNull(day), "issued, bucket")
        else -> error("Unsupported report")
    }
    val sql = "SELECT $label AS bucket, $date AS issued, " + metric.projection +
        " FROM record_rows WHERE " + scope.condition + " GROUP BY bucket, issued ORDER BY $order"
    val groups = rawQuery(sql, scope.bindings).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                require(size < MAX_STORED_ROWS && !rows.isNull(0)) { "Invalid saved report." }
                val name = rows.getString(0)
                require(name.isDisplayText(MAX_ITEM_LENGTH)) { "Invalid group name." }
                val issued = if (measure == QuestionMeasure.UNPAID) LocalDate.parse(rows.getString(1)).toString() else null
                add(ReportGroup(name, issued, metric.read(rows, 2)))
            }
        }
    }
    val entries = groups.sumOf { it.amount.entries }
    require(entries <= MAX_STORED_ROWS) { "Invalid record count." }
    if (measure == QuestionMeasure.COMPARE_EXPENSES) return compareMonths(query.today, entries, groups)
    if (entries == 0) return Aggregate(0, null)
    if (measure == QuestionMeasure.TOP_CUSTOMER) {
        // Rank exact amounts, before rounding to a displayed cent. Include every tie.
        val best = groups.maxOf { it.exact }
        val winners = groups.filter { it.exact.compareTo(best) == 0 }
        return Aggregate(entries, winners.first().item().value, winners.map { it.item() })
    }
    val total = SqlTotal(entries, groups.sumOf { it.exact }).result()
    return total.copy(items = groups.map { it.item() })
}

private data class ReportGroup(val label: String, val day: String?, val amount: SqlTotal) {
    val exact: BigDecimal get() = requireNotNull(amount.exact)
    fun item() = ReportItem(label, amount.entries, amount.result().value, day)
}

private fun compareMonths(today: LocalDate, entries: Int, groups: List<ReportGroup>): Aggregate {
    val current = YearMonth.from(today)
    val previous = current.minusMonths(1)
    val items = listOf(previous, current).map { month ->
        val key = month.toString()
        groups.singleOrNull { it.label == key }?.item() ?: ReportItem(key, 0, null)
    }
    val difference = if (groups.size == 2) (groups.last().exact - groups.first().exact).toPlainString() else null
    return Aggregate(entries, difference, items)
}
