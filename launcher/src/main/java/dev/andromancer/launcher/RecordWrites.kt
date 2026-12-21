package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate

/** Look up the exact absolute position the caller reviewed, irrespective of active search or ordering. */
internal fun SQLiteDatabase.entryAt(source: SavedDesign, position: Int): PageRow {
    require(position in 1..MAX_STORED_ROWS) { "Select an existing entry." }
    val columns = RecordColumns(source.definition.fields)
    return rawQuery("SELECT ${columns.projection}, id FROM record_rows WHERE app_id = ? " +
        "ORDER BY id LIMIT 1 OFFSET ?", arrayOf(source.id.toString(), (position - 1).toString())).use { row ->
        require(row.moveToFirst()) { "Select an existing entry." }
        PageRow(row.getLong(columns.fields.size), position - 1, columns.read(row))
    }
}

/** Only an exact unique match can be selected by a stock command or a cycle removal. */
internal fun SQLiteDatabase.entryMatching(
    source: SavedDesign, field: RecordField, value: String, error: String,
): PageRow {
    val columns = RecordColumns(source.definition.fields)
    val column = if (field.type == ArgumentType.TEXT) columns.folded(field.name)
        else columns.column(field.name, field.type)
    val sql = """SELECT ${columns.projection}, id, (SELECT COUNT(*) FROM record_rows e
        WHERE e.app_id = r.app_id AND e.id < r.id) FROM record_rows r WHERE app_id = ? AND $column = ? LIMIT 2"""
    return rawQuery(sql, arrayOf(source.id.toString(), field.normalize(value).lowercase())).use { row ->
        require(row.count == 1 && row.moveToFirst()) { error }
        PageRow(row.getLong(columns.fields.size), row.getInt(columns.fields.size + 1), columns.read(row))
    }
}

internal fun SQLiteDatabase.checkUnique(source: SavedDesign, columns: RecordColumns, entry: Record, except: Long?) {
    val cycle = isPeriodTracker(source.definition)
    val unique = if (cycle) listOf(PERIOD_START) else source.definition.form?.unique.orEmpty()
    if (unique.isEmpty()) return
    val args = mutableListOf(source.id.toString())
    val terms = mutableListOf("app_id = ?")
    if (except != null) {
        terms.add("id <> ?")
        args.add(except.toString())
    }
    for (name in unique) {
        val type = columns.fields.single { it.name == name }.type
        val col = if (type == ArgumentType.TEXT) columns.folded(name) else columns.column(name, type)
        terms.add("$col = ?")
        val value = entry.getValue(name)
        args.add(if (type == ArgumentType.DECIMAL) hundredths(value).toString() else value.lowercase())
    }
    rawQuery("SELECT 1 FROM record_rows WHERE " + terms.joinToString(" AND ") + " LIMIT 1",
        args.toTypedArray()).use {
        require(!it.moveToFirst()) {
            if (cycle) "This period start is already logged." else "That entry already exists."
        }
    }
}

internal fun SQLiteDatabase.savedBudget(id: Long): String? = rawQuery(
    "SELECT budget FROM apps WHERE id = ?", arrayOf(id.toString())
).use {
    check(it.moveToFirst())
    it.getString(0)
}

internal data class EntryWrite(val result: ActionResult, val changed: Record?)

/**
 * Use the same pure action validators as the preview, on just the one affected row.
 * Capacity, identity and uniqueness are global checks made in the same write transaction.
 */
internal fun SQLiteDatabase.writeEntry(
    source: SavedDesign, call: AppCall, rowId: Long? = null, day: LocalDate = LocalDate.now(),
): EntryWrite {
    val design = source.definition
    require(source.checkedAction(call).writes) { "Select an entry action." }
    val columns = RecordColumns(design.fields)
    val count = recordCount(source.id)
    val args = call.arguments
    val target = when (call.action) {
        "insert" -> {
            require(count < MAX_STORED_ROWS) { "Entry limit reached." }
            null
        }
        "setBudget" -> null
        "remove_start" -> entryMatching(source, design.fields.single(), args.getValue(PERIOD_START),
            "Select one logged period start to remove.")
        else -> {
            val position = args.getValue("position").toIntOrNull()
            require(position != null && position.toString() == args["position"]) { "Select an existing entry." }
            entryAt(source, position)
        }
    }
    require(rowId == null || target?.id == rowId) { RECORDS_CHANGED }
    val budget = savedBudget(source.id)
    val data = AppData(records = listOfNotNull(target?.value), budget = budget)
    // Only the target of an existing form row uses the position argument as an index.
    // A tracker can have an ordinary user-defined field with this same name.
    val projected = if (target != null && design.form != null)
        call.copy(arguments = args + ("position" to "1")) else call
    val execution = executeAction(SavedApp(source.id, source.revision, design, data), projected)
    val next = execution.data.records.singleOrNull()
    if (next != null) checkUnique(source, columns, next, target?.id)
    val size = when {
        call.action == "insert" -> {
            val id = insertRecord(source.id, columns, requireNotNull(next))
            recordStock(source, id, null, next, call.action, day)
            count + 1
        }
        target == null -> count
        else -> {
            val where = "app_id = ? AND id = ?"
            val bindings = arrayOf(source.id.toString(), target.id.toString())
            if (next == null) {
                check(delete("record_rows", where, bindings) == 1)
                count - 1
            } else {
                if (next != target.value) {
                    check(update("record_rows", columns.values(next), where, bindings) == 1)
                    recordStock(source, target.id, target.value, next, call.action, day)
                }
                count
            }
        }
    }
    if (budget != execution.data.budget) {
        val values = ContentValues().apply { put("budget", execution.data.budget) }
        check(update("apps", values, "id = ?", arrayOf(source.id.toString())) == 1)
    }
    val result = if (design.form == null) execution.result else ActionResult.Count(size)
    return EntryWrite(result, next)
}

internal fun PageRow.arguments(): Record = value.mapKeys { "old." + it.key } + ("position" to (index + 1).toString())

internal fun SQLiteDatabase.recordCommand(source: SavedDesign, request: AppRequest): CommandResponse {
    require(request.matches(registerApp(source.id, source.revision, source.definition))) { "Check the app and its actions." }
    val stock = request.action == "sell" || request.action == "receive"
    val target = if (stock) {
        val field = requireNotNull(source.definition.stockKey()) { STOCK_KEY_HINT }
        entryMatching(source, field, request.args.getValue("product"), "No single matching item. Check its name or open the app.")
    } else null
    val args = target?.arguments()?.plus("units" to request.args.getValue("units")) ?: request.args
    val action = writeEntry(source, AppCall(source.id, source.revision, request.action, args), target?.id)
    val message = when {
        stock -> {
            val units = requireNotNull(source.definition.form?.adjust)
            request.args.getValue("product") + " · " + requireNotNull(action.changed).getValue(units) + " in stock"
        }
        request.kind == "form" -> "Added entry · " + (action.result as ActionResult.Count).value
        else -> answer(action.result)
    }
    return CommandResponse(source, action.result, message)
}
