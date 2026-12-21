package dev.andromancer.launcher

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

internal data class StockItem(val id: Long, val name: String, val units: Long, val reorder: Long?) {
    val low get() = reorder != null && units <= reorder
}

internal data class StockPage(val items: List<StockItem>, val total: Int, val low: Int)
internal data class StockHistory(val movements: List<StockMovement>, val total: Int)

private fun <T> AppStore.inventory(app: SavedApp, write: Boolean = false, body: SQLiteDatabase.() -> T): T =
    forDesign(app.design(), write) {
        require(app.definition.stockKey() != null) { STOCK_KEY_HINT }
        require(recordVersion(app.id) == app.recordVersion) { RECORDS_CHANGED }
        body()
    }

private class StockColumns(design: Definition, journal: Boolean) {
    private val columns = RecordColumns(design.fields)
    private val key = requireNotNull(design.stockKey())
    private val units = "r." + columns.column(requireNotNull(design.form?.adjust), ArgumentType.DECIMAL)
    private val name = "r." + columns.column(key.name, ArgumentType.TEXT)
    private val level = if (journal) "s.level" else "NULL"
    val folded = "r." + columns.folded(key.name)
    val source = "record_rows r" + if (journal)
        " LEFT JOIN stock_reorder s ON s.app_id=r.app_id AND s.item_id=r.id" else ""
    val projection = "r.id, $name, $units, $level"
    val low = "$level IS NOT NULL AND $units <= $level * 100"
}

private fun Cursor.item(): StockItem {
    val scaled = getLong(2)
    require(getType(2) == Cursor.FIELD_TYPE_INTEGER && scaled in 0L..(MAX_STOCK_UNITS * 100L) && scaled % 100L == 0L) {
        "Invalid stock amount."
    }
    return StockItem(getLong(0), getString(1), scaled / 100, if (isNull(3)) null else getLong(3))
}

private fun SQLiteDatabase.checkItem(app: SavedApp, item: StockItem) {
    val columns = StockColumns(app.definition, hasStockJournal())
    rawQuery("SELECT ${columns.projection} FROM ${columns.source} WHERE r.app_id=? AND r.id=?",
        arrayOf(app.id.toString(), item.id.toString())).use {
        require(it.moveToFirst() && it.item() == item) { RECORDS_CHANGED }
    }
}

private fun SQLiteDatabase.lowCount(id: Long, columns: StockColumns) = rawQuery(
    "SELECT COUNT(*) FROM ${columns.source} WHERE r.app_id=? AND ${columns.low}", arrayOf(id.toString())
).use { it.moveToFirst(); it.getInt(0) }

internal fun AppStore.lowStockCount(app: SavedApp): Int = inventory(app) {
    if (!hasStockJournal()) 0 else lowCount(app.id, StockColumns(app.definition, true))
}

/** Filter before paging. The badge always covers the app, even within a search. */
internal fun AppStore.stockItems(
    app: SavedApp, lowOnly: Boolean = false, offset: Int = 0, search: String = "",
): StockPage = inventory(app) {
    require(offset in 0..MAX_STORED_ROWS && search.length <= 100) { "Check the item search." }
    val columns = StockColumns(app.definition, hasStockJournal())
    val query = search.trim().lowercase()
    val args = mutableListOf(app.id.toString())
    val source = buildString {
        append(" FROM ${columns.source} WHERE r.app_id=?")
        if (lowOnly) append(" AND ${columns.low}")
        if (query.isNotEmpty()) {
            append(" AND instr(${columns.folded},?)>0")
            args.add(query)
        }
    }
    val total = rawQuery("SELECT COUNT(*)$source", args.toTypedArray()).use { it.moveToFirst(); it.getInt(0) }
    val items = rawQuery("SELECT ${columns.projection}$source ORDER BY ${columns.folded}, r.id LIMIT ? OFFSET ?",
        (args + listOf(RECORD_PAGE_SIZE.toString(), offset.toString())).toTypedArray()).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.item()) }
    }
    StockPage(items, total, lowCount(app.id, columns))
}

internal fun AppStore.stockHistory(app: SavedApp, item: StockItem, offset: Int = 0): StockHistory = inventory(app) {
    require(offset in 0..MAX_STOCK_MOVES) { "Choose an existing page." }
    checkItem(app, item)
    if (!hasStockJournal()) return@inventory StockHistory(emptyList(), 0)
    val source = " FROM stock_movements WHERE app_id=? AND item_id=?"
    val args = arrayOf(app.id.toString(), item.id.toString())
    val total = rawQuery("SELECT COUNT(*)$source", args).use { it.moveToFirst(); it.getInt(0) }
    val moves = rawQuery("SELECT kind, day, delta, balance$source ORDER BY id DESC LIMIT ? OFFSET ?",
        args + arrayOf(RECORD_PAGE_SIZE.toString(), offset.toString())).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.movement()) }
    }
    StockHistory(moves, total)
}

internal fun AppStore.setReorder(app: SavedApp, item: StockItem, level: Long?): SavedApp = inventory(app, write = true) {
    require(level == null || level in 0..MAX_STOCK_UNITS) { "Use a whole reorder level from 0 to 999999999." }
    checkItem(app, item)
    if (level != item.reorder) {
        prepareStock(app.id, item.id, item.units, adding = 0)
        saveStockLevel(app.id, item.id, level)
        // Invalidate open reviews and backup snapshots just as a record edit would.
        execSQL("UPDATE apps SET record_version=record_version+1 WHERE id=?", arrayOf(app.id))
    }
    with(this@setReorder) { current(app.id, app.revision) }
}
