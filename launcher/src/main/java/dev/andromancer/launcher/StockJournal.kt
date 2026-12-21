package dev.andromancer.launcher

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate

internal const val MAX_STOCK_UNITS = 999_999_999L
internal const val MAX_STOCK_MOVES = ARCHIVE_TOTAL_ROWS
internal enum class StockKind { OPENING, RECEIVED, SOLD, COUNT }
internal data class StockMovement(val kind: StockKind, val day: LocalDate?, val delta: Long, val balance: Long)

internal fun SQLiteDatabase.hasStockJournal() = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='stock_movements'", null,
).use { it.moveToFirst() }

// As for workflow receipts, the owner is the actual row. A product with the same
// spelling (or a reused SQLite row ID) must never inherit an old item's history.
private fun SQLiteDatabase.installStockJournal() {
    if (hasStockJournal()) return
    check(inTransaction())
    execSQL("CREATE UNIQUE INDEX stock_owner ON record_rows(app_id, id)")
    execSQL("""CREATE TABLE stock_movements (
        id INTEGER PRIMARY KEY,
        app_id INTEGER NOT NULL,
        item_id INTEGER NOT NULL,
        kind TEXT NOT NULL CHECK (kind IN ('OPENING', 'RECEIVED', 'SOLD', 'COUNT')),
        day TEXT CHECK (day IS NOT NULL OR kind='OPENING'),
        delta INTEGER NOT NULL CHECK (delta BETWEEN -999999999 AND 999999999),
        balance INTEGER NOT NULL CHECK (balance BETWEEN 0 AND 999999999),
        FOREIGN KEY(app_id, item_id) REFERENCES record_rows(app_id, id) ON DELETE CASCADE
    )""")
    execSQL("CREATE INDEX stock_by_item ON stock_movements(app_id, item_id, id)")
    execSQL("""CREATE TABLE stock_reorder (
        app_id INTEGER NOT NULL,
        item_id INTEGER NOT NULL,
        level INTEGER NOT NULL CHECK (level BETWEEN 0 AND 999999999),
        PRIMARY KEY(app_id, item_id),
        FOREIGN KEY(app_id, item_id) REFERENCES record_rows(app_id, id) ON DELETE CASCADE
    )""")
}

private fun SQLiteDatabase.appendMovement(id: Long, row: Long, movement: StockMovement) {
    insertOrThrow("stock_movements", null, ContentValues().apply {
        put("app_id", id)
        put("item_id", row)
        put("kind", movement.kind.name)
        put("day", movement.day?.toString())
        put("delta", movement.delta)
        put("balance", movement.balance)
    })
}

/** Run inside the record write. Never assign a made-up opening date to a pre-upgrade balance. */
internal fun SQLiteDatabase.recordStock(
    source: SavedDesign, row: Long, before: Record?, after: Record, action: String, day: LocalDate,
) {
    if (source.definition.stockKey() == null) return
    val field = requireNotNull(source.definition.form?.adjust)
    if (before != null && before.getValue(field) == after.getValue(field)) return
    fun units(values: Record) = values.getValue(field).toBigDecimal().longValueExact().also {
        require(it in 0..MAX_STOCK_UNITS) { "Check the whole units for this item." }
    }
    val opening = before?.let(::units)
    val balance = units(after)
    val delta = balance - (opening ?: 0L)
    val kind = when (action) {
        "insert" -> StockKind.OPENING
        "receive" -> StockKind.RECEIVED
        "sell" -> StockKind.SOLD
        "update" -> StockKind.COUNT
        else -> error("Unexpected inventory action.")
    }
    check((kind == StockKind.OPENING) == (opening == null))
    check(when (kind) {
        StockKind.SOLD -> delta < 0
        StockKind.RECEIVED -> delta > 0
        StockKind.COUNT -> delta != 0L
        StockKind.OPENING -> delta >= 0
    })
    prepareStock(source.id, row, opening, adding = 1)
    appendMovement(source.id, row, StockMovement(kind, day, delta, balance))
}

internal fun SQLiteDatabase.prepareStock(id: Long, row: Long, opening: Long?, adding: Int) {
    installStockJournal()
    val previous = rawQuery("SELECT balance FROM stock_movements WHERE app_id=? AND item_id=? ORDER BY id DESC LIMIT 1",
        arrayOf(id.toString(), row.toString())).use { if (it.moveToFirst()) it.getLong(0) else null }
    require(previous == null || previous == opening) { "The stock history and available units differ. Reopen this app." }
    val legacy = previous == null && opening != null
    val extra = adding + if (legacy) 1 else 0
    if (extra > 0) {
        val count = rawQuery("SELECT COUNT(*) FROM stock_movements WHERE app_id=?", arrayOf(id.toString()))
            .use { it.moveToFirst(); it.getInt(0) }
        // An inventory must fit its own item rows as well as its movements in the archive.
        // Check after the row write so a newly inserted product is counted too.
        require(count + extra + recordCount(id) <= ARCHIVE_TOTAL_ROWS) {
            "This inventory reached the backup row limit. No changes were saved."
        }
    }
    if (legacy) {
        val units = requireNotNull(opening)
        appendMovement(id, row, StockMovement(StockKind.OPENING, null, units, units))
    }
}

internal fun Cursor.movement() = StockMovement(
    StockKind.valueOf(getString(0)), getString(1)?.let(LocalDate::parse), getLong(2), getLong(3),
)

internal fun SQLiteDatabase.saveStockLevel(id: Long, row: Long, level: Long?) {
    if (level == null) {
        check(delete("stock_reorder", "app_id=? AND item_id=?", arrayOf(id.toString(), row.toString())) == 1)
    } else {
        val data = ContentValues().apply { put("app_id", id); put("item_id", row); put("level", level) }
        check(insertWithOnConflict("stock_reorder", null, data, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }
}

internal fun SQLiteDatabase.captureStock(id: Long, rowKeys: Map<Long, Int>): List<ArchivedStock> {
    if (!hasStockJournal()) return emptyList()
    val args = arrayOf(id.toString())
    val levels = rawQuery("SELECT item_id, level FROM stock_reorder WHERE app_id=?", args).use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getLong(1)) }
    }
    val all = linkedMapOf<Long, MutableList<StockMovement>>()
    rawQuery("SELECT kind, day, delta, balance, item_id FROM stock_movements WHERE app_id=? " +
        "ORDER BY item_id, id LIMIT " + (MAX_STOCK_MOVES + 1), args).use { cursor ->
        require(cursor.count <= MAX_STOCK_MOVES) { BAD_ARCHIVE }
        while (cursor.moveToNext()) all.getOrPut(cursor.getLong(4)) { mutableListOf() }.add(cursor.movement())
    }
    require(all.keys.containsAll(levels.keys)) { BAD_ARCHIVE }
    return all.map { (row, movements) ->
        ArchivedStock(requireNotNull(rowKeys[row]) { BAD_ARCHIVE }, levels[row], movements)
    }
}

internal fun SQLiteDatabase.restoreStock(id: Long, rows: Map<Int, Long>, stock: List<ArchivedStock>) {
    // Archive validation already checked every delta, item and final balance.
    installStockJournal()
    for (item in stock) {
        val row = rows.getValue(item.row)
        for (move in item.movements) appendMovement(id, row, move)
        item.reorder?.let { saveStockLevel(id, row, it) }
    }
}
