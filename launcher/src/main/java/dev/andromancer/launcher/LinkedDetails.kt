package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

internal const val MAX_LINKED_DETAILS = 10_000

/** Only a new three-screen design, an approved attachment or a restore installs these tables.
 * The membership key prevents inserting detail rows for a different, two-screen app. */
internal fun SQLiteDatabase.installLinkedDetails(appId: Long) {
    installLinkedDetailTables()
    execSQL("INSERT OR IGNORE INTO linked_detail_apps(app_id) VALUES(?)", arrayOf<Any>(appId))
}

/** Related lists also need the physical FK target, even when the app has no legacy details. */
internal fun SQLiteDatabase.installLinkedDetailTables() {
    check(inTransaction())
    execSQL("""CREATE TABLE IF NOT EXISTS linked_detail_apps (
        app_id INTEGER PRIMARY KEY REFERENCES apps(id) ON DELETE CASCADE)""")
    execSQL("""CREATE TABLE IF NOT EXISTS linked_details (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES linked_detail_apps(app_id) ON DELETE CASCADE,
        parent_id INTEGER NOT NULL,
        payload TEXT NOT NULL,
        amount TEXT,
        FOREIGN KEY (app_id,parent_id) REFERENCES linked_rows(app_id,id))""")
    execSQL("CREATE INDEX IF NOT EXISTS linked_details_scope ON linked_details(app_id,parent_id,id)")
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_details_parent BEFORE INSERT ON linked_details
        WHEN NOT EXISTS (
            SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.parent_id AND parent_id IS NOT NULL
        ) BEGIN SELECT RAISE(ABORT, 'Invalid detail parent'); END""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_details_identity
        BEFORE UPDATE OF id,app_id,parent_id ON linked_details
        WHEN old.id IS NOT new.id OR old.app_id IS NOT new.app_id OR old.parent_id IS NOT new.parent_id
        BEGIN SELECT RAISE(ABORT, 'Detail identity cannot change'); END""")
    for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
        execSQL("""CREATE TRIGGER IF NOT EXISTS linked_details_version_$event AFTER $event ON linked_details
            BEGIN UPDATE apps SET record_version=record_version+1 WHERE id=$row.app_id; END""")
    }
}

internal fun SQLiteDatabase.linkedDetailCount(appId: Long, expected: Boolean?): Int {
    val installed = rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='linked_detail_apps'", null,
    ).use { it.moveToFirst() }
    val enabled = installed && rawQuery(
        "SELECT 1 FROM linked_detail_apps WHERE app_id=?", arrayOf(appId.toString()),
    ).use { it.moveToFirst() }
    check(expected == null || enabled == expected)
    if (!enabled) return 0
    return rawQuery("SELECT count(*) FROM linked_details WHERE app_id=?", arrayOf(appId.toString())).use {
        check(it.moveToFirst())
        it.getInt(0).also { count -> check(count in 0..MAX_LINKED_DETAILS) }
    }
}
