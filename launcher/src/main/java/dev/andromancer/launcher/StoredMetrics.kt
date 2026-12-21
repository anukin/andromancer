package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private const val BAD_SERIES = "Invalid saved dates."
private const val BAD_GROUP = "Invalid saved group."

private data class DaySeries(val latest: LocalDate, val interval: Long) {
    fun next() = latest.plusDays(interval).takeIf { it.year in 1..9999 }
}

// Duplicate or out-of-order days have the same effect as in metricValue and nextPeriodEstimate.
private fun SQLiteDatabase.daySeries(source: SavedDesign, name: String): DaySeries? {
    val day = RecordColumns(source.definition.fields).column(name, ArgumentType.DATE)
    val sql = """SELECT COUNT(*), COUNT($day), COUNT(DISTINCT $day), MIN($day), MAX($day)
                 FROM record_rows WHERE app_id = ?"""
    return rawQuery(sql, arrayOf(source.id.toString())).use {
        check(it.moveToFirst())
        val count = it.getInt(0)
        require(count in 0..MAX_STORED_ROWS && count == it.getInt(1)) { BAD_SERIES }
        val intervals = it.getInt(2) - 1
        if (intervals < 1) return@use null
        val last = LocalDate.parse(it.getString(4))
        val span = ChronoUnit.DAYS.between(LocalDate.parse(it.getString(3)), last)
        DaySeries(last, (span + intervals / 2) / intervals)
    }
}

internal fun SQLiteDatabase.periodEstimate(source: SavedDesign): LocalDate? =
    if (isPeriodTracker(source.definition)) daySeries(source, PERIOD_START)?.next() else null

// Check every stored loan, including loans that would become current after a deletion.
// Decimal columns are stored in hundredths, so 1..1200 months maps to 100..120000.
private fun SQLiteDatabase.checkLoans(source: SavedDesign, metric: Metric) {
    val columns = RecordColumns(source.definition.fields)
    val (principal, rate, term) = metric.args.map { columns.column(it, ArgumentType.DECIMAL) }
    val sql = """SELECT COUNT(*), COUNT(CASE WHEN $principal > 0 AND $rate IS NOT NULL AND
                 $term BETWEEN 100 AND 120000 AND $term % 100 = 0 THEN 1 END)
                 FROM record_rows WHERE app_id = ?"""
    rawQuery(sql, arrayOf(source.id.toString())).use {
        check(it.moveToFirst())
        require(it.getInt(0) in 0..MAX_STORED_ROWS && it.getInt(0) == it.getInt(1)) {
            "Check the principal, rate and loan term."
        }
    }
}

private fun SQLiteDatabase.latestRecord(source: SavedDesign): Record? {
    val columns = RecordColumns(source.definition.fields)
    val sql = "SELECT " + columns.projection + " FROM record_rows WHERE app_id = ? ORDER BY id DESC LIMIT 1"
    return rawQuery(sql, arrayOf(source.id.toString())).use { if (it.moveToFirst()) columns.read(it) else null }
}

/** Called inside the snapshot that reads the page. The page itself is never an input to a metric. */
internal fun SQLiteDatabase.storedMetrics(
    source: SavedDesign, budget: String?, today: LocalDate = LocalDate.now(),
): Map<Metric, String> {
    val spec = source.definition.form ?: return emptyMap()
    if (invoiceIssue(source.definition) != null) return emptyMap()
    val latest by lazy { latestRecord(source) }
    val series = mutableMapOf<String, DaySeries?>()
    val checkedLoans = mutableSetOf<List<String>>()
    return spec.metrics.associateWith { metric ->
        when (metric.op) {
            "count" -> aggregateRecords(source, metric).entries.toString()
            "sum", "product" -> aggregateRecords(source, metric).value ?: "0.00"
            "remaining" -> {
                val (limit, amount) = metric.args
                val value = budget ?: latest?.getValue(limit) ?: return@associateWith "No entries"
                validateFormRows(spec, emptyList(), value)
                val spent = aggregateRecords(source, FormCatalog.metric("sum", listOf(amount))).value
                (value.toBigDecimal() - (spent ?: "0.00").toBigDecimal()).toPlainString()
            }
            "forecast", "meanDays" -> {
                val name = metric.args.single()
                if (name !in series) series[name] = daySeries(source, name)
                val dates = series[name] ?: return@associateWith "Need two dates"
                if (metric.op == "meanDays") dates.interval.toString()
                else dates.next()?.toString() ?: "Out of range"
            }
            "streak" -> streaks(source, metric, today).values.single()
            "payment", "interest" -> {
                if (checkedLoans.add(metric.args)) checkLoans(source, metric)
                metricValue(metric, listOfNotNull(latest))
            }
            else -> throw IllegalArgumentException("Unknown calculation.")
        }
    }
}

private data class SelectedGroups(val key: String, val labels: Map<String, String>) {
    fun scope(source: SavedDesign): RecordScope {
        val parameters = labels.keys.joinToString { "?" }
        return RecordScope("app_id = ? AND $key IN ($parameters)",
            (listOf(source.id.toString()) + labels.keys).toTypedArray())
    }
}

// The cursor streams day and group only. After counting a day, only its predecessor can extend
// the streak, so duplicates, future dates and entries before a gap cannot change the result.
private fun SQLiteDatabase.streaks(
    source: SavedDesign, metric: Metric, today: LocalDate, groups: SelectedGroups? = null,
): Map<String, String> {
    val day = RecordColumns(source.definition.fields).column(metric.args.single(), ArgumentType.DATE)
    val counts = groups?.labels?.keys?.associateWithTo(mutableMapOf()) { 0L } ?: mutableMapOf("" to 0L)
    val scope = groups?.scope(source) ?: RecordScope("app_id = ?", arrayOf(source.id.toString()))
    val key = groups?.key ?: "''"
    val sql = "SELECT $key, $day FROM record_rows WHERE " + scope.condition + " ORDER BY $day DESC"
    rawQuery(sql, scope.bindings).use { rows ->
        require(rows.count <= MAX_STORED_ROWS) { BAD_SERIES }
        while (rows.moveToNext()) {
            require(!rows.isNull(0) && !rows.isNull(1)) { BAD_SERIES }
            val name = rows.getString(0)
            val streak = counts.getValue(name)
            if (rows.getString(1) == today.minusDays(streak).toString()) counts[name] = streak + 1
        }
    }
    return counts.mapValues { it.value.toString() }
}

// Choose by first insertion so the heading preserves the original spelling. Each selected key
// then sees all matching entries, even if its first and last records are many pages apart.
private fun SQLiteDatabase.selectGroups(source: SavedDesign, offset: Int, name: String, lookAhead: Boolean): SelectedGroups {
    val fields = source.definition.fields
    val field = fields.single { it.name == name }
    val columns = RecordColumns(fields)
    val label = columns.column(name, field.type)
    val key = if (field.type == ArgumentType.TEXT && name != source.definition.form?.pdf) columns.folded(name)
        else label
    val sql = """SELECT $key, $label FROM record_rows WHERE app_id = ? AND id IN (
                   SELECT MIN(id) FROM record_rows WHERE app_id = ? GROUP BY $key
                   ORDER BY MIN(id) LIMIT ${pageLimit(lookAhead)} OFFSET ?)
                 ORDER BY id"""
    val id = source.id.toString()
    val labels = rawQuery(sql, arrayOf(id, id, offset.toString())).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                require(!rows.isNull(0) && !rows.isNull(1)) { BAD_GROUP }
                val value = if (field.type == ArgumentType.DECIMAL)
                    BigDecimal.valueOf(rows.getLong(1), 2).toPlainString() else rows.getString(1)
                require(field.normalize(value) == value) { BAD_GROUP }
                if (key != label) require(rows.getString(0) == value.lowercase()) { BAD_GROUP }
                put(rows.getString(0), value)
            }
        }
    }
    return SelectedGroups(key, labels)
}

private fun SQLiteDatabase.groupTotals(
    source: SavedDesign, metric: Metric, groups: SelectedGroups,
): Map<String, String> {
    val measure = SqlMeasure(RecordColumns(source.definition.fields), metric)
    val scope = groups.scope(source)
    val sql = "SELECT " + groups.key + ", " + measure.projection +
        " FROM record_rows WHERE " + scope.condition + " GROUP BY " + groups.key
    return rawQuery(sql, scope.bindings).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                put(rows.getString(0), requireNotNull(measure.read(rows, 1).result().value) { BAD_GROUP })
            }
            require(keys == groups.labels.keys) { BAD_GROUP }
        }
    }
}

// Request one extra name only when deciding whether to offer a next page.
private fun pageLimit(lookAhead: Boolean) = if (lookAhead) RECORD_PAGE_SIZE + 1 else RECORD_PAGE_SIZE

internal fun SQLiteDatabase.groupPage(
    source: SavedDesign, offset: Int, lookAhead: Boolean = false, today: LocalDate = LocalDate.now(),
): Map<String, List<String>> {
    require(offset in 0..MAX_STORED_ROWS) { "Invalid group page." }
    val spec = source.definition.form ?: return emptyMap()
    val name = spec.group ?: return emptyMap()
    invoiceIssue(source.definition)?.let { throw IllegalArgumentException(it) }
    val shown = spec.metrics.filter { it.op in setOf("count", "sum", "product", "streak") }
    if (shown.isEmpty()) return emptyMap()
    val groups = selectGroups(source, offset, name, lookAhead)
    if (groups.labels.isEmpty()) return emptyMap()
    val amounts = shown.associateWith {
        if (it.op == "streak") streaks(source, it, today, groups) else groupTotals(source, it, groups)
    }
    return groups.labels.entries.associate { (key, label) ->
        label to shown.map { it.label + " " + amounts.getValue(it).getValue(key) }
    }
}

private fun SavedDesign.pdfField(): String {
    invoiceIssue(definition)?.let { throw IllegalArgumentException(it) }
    return requireNotNull(definition.form?.pdf) { "Choose an invoice app." }
}

/** Search ignores case, but the list and PDF both preserve exact recipient identity. */
internal fun SQLiteDatabase.recipients(
    source: SavedDesign, search: String, offset: Int, lookAhead: Boolean = false,
): List<String> {
    val query = search.trim()
    require(offset in 0..MAX_STORED_ROWS && search.length <= MAX_ITEM_LENGTH &&
        (query.isEmpty() || query.isDisplayText(MAX_ITEM_LENGTH))) { "Invalid customer search." }
    val field = source.pdfField()
    val columns = RecordColumns(source.definition.fields)
    val name = columns.column(field, ArgumentType.TEXT)
    val key = columns.key(field)
    val sql = """SELECT DISTINCT $name FROM record_rows WHERE app_id = ? AND instr($key, ?) > 0
                 ORDER BY $name LIMIT ${pageLimit(lookAhead)} OFFSET ?"""
    val args = arrayOf(source.id.toString(), equalKey(query), offset.toString())
    return rawQuery(sql, args).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                require(!rows.isNull(0) && rows.getString(0).isDisplayText(MAX_ITEM_LENGTH)) { BAD_GROUP }
                add(rows.getString(0))
            }
        }
    }
}

internal fun SQLiteDatabase.invoiceRows(source: SavedDesign, customer: String): List<Record> {
    val field = source.pdfField()
    val columns = RecordColumns(source.definition.fields)
    val name = columns.column(field, ArgumentType.TEXT)
    require(customer.isDisplayText(MAX_ITEM_LENGTH)) { "Choose a customer with saved entries." }
    val sql = "SELECT " + columns.projection + " FROM record_rows WHERE app_id = ? AND $name = ?" +
        " ORDER BY id LIMIT " + (MAX_ITEMS + 1)
    val selected = rawQuery(sql, arrayOf(source.id.toString(), customer)).use { rows ->
        require(rows.count > 0) { "Choose a customer with saved entries." }
        require(rows.count <= MAX_ITEMS) {
            "This customer has more than $MAX_ITEMS entries. The PDF would be incomplete."
        }
        buildList { while (rows.moveToNext()) add(columns.read(rows)) }
    }
    return validateData(source.definition, AppData(records = selected)).records
}
