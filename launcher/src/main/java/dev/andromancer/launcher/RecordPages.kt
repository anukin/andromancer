package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.YearMonth

internal const val MAX_STORED_ROWS = 10_000
internal const val RECORD_PAGE_SIZE = 25

/** The public position is the insertion index. The identity survives filtering and sorting. */
internal data class PageRow(val id: Long, val index: Int, val value: Record)

internal data class PageCursor(
    val appId: Long, val revision: Int, val version: Long,
    val search: String, val day: LocalDate?, val filters: Record,
    val id: Long, val date: String?,
)

internal data class RecordPage(
    val rows: List<PageRow>, val total: Int, val sums: Map<String, String>, val next: PageCursor?,
    val marked: Set<String>,
)

internal data class RecordOverview(
    val count: Int, val metrics: Map<Metric, String>, val estimate: LocalDate?, val first: RecordPage,
    val asOf: LocalDate,
)

internal const val RECORDS_CHANGED = "The entries changed. Reopen the app to refresh them."

internal fun SQLiteDatabase.recordCount(id: Long): Int = rawQuery(
    "SELECT COUNT(*) FROM record_rows WHERE app_id = ?", arrayOf(id.toString())
).use {
    check(it.moveToFirst())
    it.getInt(0).also { count -> require(count in 0..MAX_STORED_ROWS) { "Invalid record count." } }
}

/** Match literal text, the ISO day, or the same two-place decimal shown on the entry card. */
private fun RecordColumns.pageScope(
    id: Long, search: String, day: LocalDate?, filters: Record, dateColumn: String?,
): RecordScope {
    val base = scope(id, filters)
    val terms = mutableListOf(base.condition)
    val args = base.bindings.toMutableList()
    if (day != null) {
        require(dateColumn != null && day.year in 1..9999) { "Choose a valid date." }
        terms.add("$dateColumn = ?")
        args.add(day.toString())
    }
    if (search.isNotEmpty()) {
        val names = fields.map { (name, type) ->
            val col = column(name, type)
            val expression = when (type) {
                ArgumentType.TEXT -> key(name)
                ArgumentType.DECIMAL -> "printf('%d.%02d', $col / 100, $col % 100)"
                ArgumentType.DATE -> col
                ArgumentType.POSITION -> error("Invalid record type")
            }
            args.add(search)
            "instr($expression, ?) > 0"
        }
        terms.add(names.joinToString(" OR ", "(", ")"))
    }
    return RecordScope(terms.joinToString(" AND "), args.toTypedArray())
}

private fun SQLiteDatabase.calendarDays(id: Long, month: YearMonth, date: String): Set<String> {
    val sql = "SELECT DISTINCT $date FROM record_rows WHERE app_id = ? AND $date BETWEEN ? AND ?"
    val args = arrayOf(id.toString(), month.atDay(1).toString(), month.atEndOfMonth().toString())
    return rawQuery(sql, args).use { rows ->
        buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
    }
}

/** A cursor only belongs to one immutable query and one version of that app's rows. */
internal fun SQLiteDatabase.readPage(
    source: SavedDesign, version: Long, after: PageCursor? = null, search: String = "",
    day: LocalDate? = null, filters: Record = emptyMap(),
): RecordPage {
    val design = source.definition
    val columns = RecordColumns(design.fields)
    val dated = design.form != null || isPeriodTracker(design)
    val date = if (dated) design.fields.firstOrNull { it.type == ArgumentType.DATE } else null
    val col = date?.let { columns.column(it.name, it.type) }
    require(search.isBlank() || search.trim().isDisplayText(MAX_ITEM_LENGTH)) { "Use a shorter search." }
    val key = equalKey(search.trim())
    val scope = columns.pageScope(source.id, key, day, filters, col)
    val args = scope.bindings.toMutableList()
    val continuation = when {
        after == null -> ""
        after.appId != source.id || after.revision != source.revision || after.version != version ||
            after.search != key || after.day != day || after.filters != filters ->
            throw IllegalArgumentException(RECORDS_CHANGED)
        col == null -> {
            args.add(after.id.toString())
            " AND id < ?"
        }
        else -> {
            args.add(requireNotNull(after.date))
            args.add(after.date)
            args.add(after.id.toString())
            " AND ($col < ? OR ($col = ? AND id > ?))"
        }
    }
    // Preserve the small-app order, including insertion order for ties on the same day.
    val order = if (col == null) "id DESC" else "$col DESC, id ASC"
    val sql = """SELECT ${columns.projection}, page.id, (SELECT COUNT(*) FROM record_rows earlier
            WHERE earlier.app_id = page.app_id AND earlier.id < page.id)
        FROM (SELECT ${columns.projection}, id, app_id FROM record_rows
            WHERE ${scope.condition}$continuation ORDER BY $order LIMIT ${RECORD_PAGE_SIZE + 1}) page
        ORDER BY $order"""
    var more = false
    val rows = rawQuery(sql, args.toTypedArray()).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                if (size == RECORD_PAGE_SIZE) {
                    more = true
                    break
                }
                val value = columns.read(cursor)
                require(normalizeRecord(design.fields, value) == value) { "Invalid stored record." }
                add(PageRow(cursor.getLong(columns.fields.size), cursor.getInt(columns.fields.size + 1), value))
            }
        }
    }
    val next = if (more) {
        val last = rows.last()
        PageCursor(source.id, source.revision, version, key, day, filters.toMap(), last.id,
            date?.let { last.value.getValue(it.name) })
    } else null
    val numeric = if (design.kind == "records") design.fields.filter { it.type == ArgumentType.DECIMAL }
        else emptyList()
    val measures = numeric.map { SqlMeasure(columns, FormCatalog.metric("sum", listOf(it.name))) }
    val summary = (listOf("COUNT(*)") + measures.map { it.projection }).joinToString()
    val (count, sums) = rawQuery("SELECT $summary FROM record_rows WHERE " + scope.condition,
        scope.bindings).use { cursor ->
        check(cursor.moveToFirst())
        val count = cursor.getInt(0)
        require(count in 0..MAX_STORED_ROWS) { "Invalid record count." }
        count to numeric.indices.associate { index ->
            numeric[index].name to (measures[index].read(cursor, 1 + index * 3).result().value ?: "0.00")
        }
    }
    val marked = if (day == null) emptySet() else calendarDays(source.id, YearMonth.from(day), requireNotNull(col))
    return RecordPage(rows, count, sums, next, marked)
}
