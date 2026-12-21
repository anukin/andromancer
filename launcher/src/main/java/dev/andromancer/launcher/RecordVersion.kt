package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** Upgrade a v4 store without moving any row or changing any existing value. */
internal fun SQLiteDatabase.addFoldedKeys() {
    for (i in 0 until MAX_FIELDS) execSQL("ALTER TABLE record_rows ADD COLUMN fold_$i TEXT")
    val names = (0 until MAX_FIELDS).joinToString { "text_$it" }
    var after = 0L
    while (true) {
        val batch = rawQuery("SELECT id, $names FROM record_rows WHERE id > ? ORDER BY id LIMIT 100",
            arrayOf(after.toString())).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    after = rows.getLong(0)
                    val changes = ContentValues()
                    for (i in 0 until MAX_FIELDS) {
                        if (!rows.isNull(i + 1)) changes.put("fold_$i", rows.getString(i + 1).lowercase())
                    }
                    add(after to changes)
                }
            }
        }
        if (batch.isEmpty()) break
        for ((id, values) in batch) if (values.size() > 0) {
            check(update("record_rows", values, "id = ?", arrayOf(id.toString())) == 1)
        }
    }
}

/** A row change invalidates cursors and open confirmations, including a delete/reinsert with the same id. */
internal fun SQLiteDatabase.trackRecordChanges() {
    execSQL("ALTER TABLE apps ADD COLUMN record_version INTEGER NOT NULL DEFAULT 0")
    for ((event, ref) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
        execSQL("""CREATE TRIGGER record_version_$event AFTER $event ON record_rows BEGIN
            UPDATE apps SET record_version = record_version + 1 WHERE id = $ref.app_id;
        END""")
    }
    execSQL("""CREATE TRIGGER budget_version AFTER UPDATE OF budget ON apps WHEN OLD.budget IS NOT NEW.budget BEGIN
        UPDATE apps SET record_version = record_version + 1 WHERE id = NEW.id;
    END""")
    execSQL("CREATE INDEX records_by_item ON record_rows(app_id, fold_0) WHERE fold_0 IS NOT NULL")
}

internal fun SQLiteDatabase.recordVersion(id: Long): Long = rawQuery(
    "SELECT record_version FROM apps WHERE id = ?", arrayOf(id.toString())
).use {
    require(it.moveToFirst()) { "Saved app not found." }
    it.getLong(0)
}
