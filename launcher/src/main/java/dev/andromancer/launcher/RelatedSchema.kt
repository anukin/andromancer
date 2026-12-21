package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

internal fun SQLiteDatabase.hasRelatedStorage(): Boolean = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='related_screens'", null,
).use { it.moveToFirst() }

internal fun SQLiteDatabase.ensureRelated(appId: Long, spec: LinkedSpec) {
    if (spec.related.isEmpty()) return
    checkLinkedArchiveTarget(appId, spec)
    if (!hasRelatedStorage()) installRelatedTables()
    val installed = rawQuery("SELECT screen,owner_screen FROM related_screens WHERE app_id=? ORDER BY screen",
        arrayOf(appId.toString())).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getInt(0) to cursor.getInt(1)) }
    }
    val required = spec.related.mapIndexed { index, screen -> (index + FIRST_RELATED) to screen.owner }
    check(required.take(installed.size) == installed)
    for ((screen, owner) in required.drop(installed.size)) {
        execSQL("INSERT INTO related_screens(app_id,screen,owner_screen) VALUES(?,?,?)", arrayOf<Any>(appId, screen, owner))
    }
}

private fun SQLiteDatabase.installRelatedTables() {
    installLinkedDetailTables()
    execSQL("CREATE UNIQUE INDEX IF NOT EXISTS linked_details_app_id ON linked_details(app_id,id)")
    execSQL("""CREATE TABLE related_screens (
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        screen INTEGER NOT NULL CHECK(screen BETWEEN 3 AND 5),
        owner_screen INTEGER NOT NULL CHECK(owner_screen>=0 AND owner_screen<screen),
        PRIMARY KEY(app_id,screen),
        UNIQUE(app_id,screen,owner_screen))""")
    execSQL("""CREATE TABLE related_rows (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        screen INTEGER NOT NULL,
        owner_screen INTEGER NOT NULL,
        legacy_owner_id INTEGER,
        detail_owner_id INTEGER,
        extra_owner_id INTEGER,
        payload TEXT NOT NULL,
        amount TEXT,
        UNIQUE(app_id,screen,id),
        FOREIGN KEY(app_id,screen,owner_screen) REFERENCES related_screens(app_id,screen,owner_screen),
        FOREIGN KEY(app_id,legacy_owner_id) REFERENCES linked_rows(app_id,id),
        FOREIGN KEY(app_id,detail_owner_id) REFERENCES linked_details(app_id,id),
        FOREIGN KEY(app_id,owner_screen,extra_owner_id) REFERENCES related_rows(app_id,screen,id),
        CHECK((owner_screen IN (0,1) AND legacy_owner_id IS NOT NULL AND detail_owner_id IS NULL AND extra_owner_id IS NULL)
            OR (owner_screen=2 AND legacy_owner_id IS NULL AND detail_owner_id IS NOT NULL AND extra_owner_id IS NULL)
            OR (owner_screen>=3 AND legacy_owner_id IS NULL AND detail_owner_id IS NULL AND extra_owner_id IS NOT NULL)))""")
    execSQL("CREATE INDEX related_legacy_owner ON related_rows(app_id,legacy_owner_id,screen,owner_screen,id)")
    execSQL("CREATE INDEX related_detail_owner ON related_rows(app_id,detail_owner_id,screen,id)")
    execSQL("CREATE INDEX related_extra_owner ON related_rows(app_id,owner_screen,extra_owner_id,screen,id)")
    execSQL("""CREATE TRIGGER related_screen_identity BEFORE UPDATE ON related_screens
        WHEN OLD.app_id IS NOT NEW.app_id OR OLD.screen IS NOT NEW.screen OR OLD.owner_screen IS NOT NEW.owner_screen
        BEGIN SELECT RAISE(ABORT,'Related screen identity cannot change'); END""")
    execSQL("""CREATE TRIGGER related_row_legacy_owner BEFORE INSERT ON related_rows
        WHEN NEW.owner_screen IN (0,1) AND NOT EXISTS (
            SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.legacy_owner_id
                AND (parent_id IS NULL)=(NEW.owner_screen=0))
        BEGIN SELECT RAISE(ABORT,'Invalid related owner'); END""")
    execSQL("""CREATE TRIGGER related_row_identity BEFORE UPDATE ON related_rows
        WHEN OLD.id IS NOT NEW.id OR OLD.app_id IS NOT NEW.app_id OR OLD.screen IS NOT NEW.screen
          OR OLD.owner_screen IS NOT NEW.owner_screen OR OLD.legacy_owner_id IS NOT NEW.legacy_owner_id
          OR OLD.detail_owner_id IS NOT NEW.detail_owner_id OR OLD.extra_owner_id IS NOT NEW.extra_owner_id
        BEGIN SELECT RAISE(ABORT,'Related row identity cannot change'); END""")
    for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
        execSQL("""CREATE TRIGGER related_rows_version_$event AFTER $event ON related_rows
            BEGIN UPDATE apps SET record_version=record_version+1 WHERE id=$row.app_id; END""")
    }
}
