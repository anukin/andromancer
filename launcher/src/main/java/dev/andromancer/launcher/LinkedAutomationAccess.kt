package dev.andromancer.launcher

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

private const val ACCESS_CHANGED = "The app, its records or its automation permission changed. Review it again."
private const val ACCESS_TABLE = "linked_automation_access"
private const val RECEIPT_TABLE = "linked_automation_receipts"

internal data class AutomationAccess(val generation: Long, val allowed: Boolean, val completed: Int)

internal class AutomationAccessReview private constructor(
    private val issuer: AppStore,
    val app: SavedApp,
    private val before: AutomationAccess,
    val allow: Boolean,
) {
    fun save(store: AppStore): AutomationAccess {
        require(store === issuer) { ACCESS_CHANGED }
        return store.forDesign(app.design(), writing = true) {
            val current = checkedAccess(app)
            require(current == before) { ACCESS_CHANGED }
            require(current.generation in 0L until Long.MAX_VALUE) { "This app has reached its permission revision limit." }
            installAutomationAccess()
            val next = current.copy(generation = current.generation + 1, allowed = allow)
            val values = ContentValues().apply {
                put("revision", app.revision)
                put("generation", next.generation)
                put("allowed", if (next.allowed) 1 else 0)
            }
            if (current.generation == 0L) {
                values.put("app_id", app.id)
                check(insertOrThrow(ACCESS_TABLE, null, values) == app.id)
            } else {
                check(update(ACCESS_TABLE, values, "app_id=?", arrayOf(app.id.toString())) == 1)
            }
            next
        }
    }

    companion object {
        fun read(store: AppStore, app: SavedApp, expected: AutomationAccess, allow: Boolean): AutomationAccessReview =
            store.forDesign(app.design(), writing = false) {
                val current = checkedAccess(app)
                require(current == expected) { ACCESS_CHANGED }
                require(!allow || app.definition.linked?.automation != null) { "Add an automation before allowing it." }
                require(current.allowed != allow) { "The automation permission already has this setting." }
                AutomationAccessReview(store, app, current, allow)
            }
    }
}

internal fun AppStore.automationAccess(app: SavedApp): AutomationAccess = forDesign(app.design(), writing = false) {
    checkedAccess(app)
}

internal fun AppStore.reviewAutomationAccess(app: SavedApp, expected: AutomationAccess, allow: Boolean): AutomationAccessReview =
    AutomationAccessReview.read(this, app, expected, allow)

private fun SQLiteDatabase.checkedAccess(app: SavedApp): AutomationAccess {
    require(app.definition.linked != null && recordVersion(app.id) == app.recordVersion) { ACCESS_CHANGED }
    return readAutomationAccess(app)
}

/** Also used after an event writes rows, so this pins the design without pinning the pre-write record version. */
internal fun SQLiteDatabase.currentAutomationAccess(app: SavedApp): AutomationAccess {
    require(app.definition.linked != null && rawQuery(
        "SELECT revision,definition FROM revisions WHERE app_id=? ORDER BY revision DESC LIMIT 1", arrayOf(app.id.toString()),
    ).use { it.moveToFirst() && it.getInt(0) == app.revision && parseDefinition(it.getString(1)) == app.definition }) {
        ACCESS_CHANGED
    }
    return readAutomationAccess(app)
}

private fun SQLiteDatabase.installAutomationAccess() {
    if (hasAutomationTable(ACCESS_TABLE)) return
    execSQL("""CREATE TABLE IF NOT EXISTS $ACCESS_TABLE (
        app_id INTEGER PRIMARY KEY REFERENCES apps(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL,
        generation INTEGER NOT NULL CHECK(generation > 0),
        allowed INTEGER NOT NULL CHECK(allowed IN (0,1)),
        FOREIGN KEY (app_id,revision) REFERENCES revisions(app_id,revision) ON DELETE CASCADE)""")
}

private fun SQLiteDatabase.readAutomationAccess(app: SavedApp): AutomationAccess {
    val args = arrayOf(app.id.toString())
    val completed = if (!hasAutomationTable(RECEIPT_TABLE)) 0 else
        rawQuery("SELECT count(*) FROM $RECEIPT_TABLE WHERE app_id=?", args).use { row ->
            check(row.moveToFirst())
            row.getInt(0).also { check(it in 0..MAX_LINKED_CHILDREN) }
        }
    if (!hasAutomationTable(ACCESS_TABLE)) return AutomationAccess(0, false, completed)
    return rawQuery("SELECT revision,generation,allowed FROM $ACCESS_TABLE WHERE app_id=?", args).use { row ->
        if (!row.moveToFirst()) AutomationAccess(0, false, completed)
        else AutomationAccess(row.getLong(1),
            row.getInt(0) == app.revision && row.getInt(2) == 1 && app.definition.linked?.automation != null, completed)
    }
}

internal data class AutomationReceipt(val revision: Int, val childId: Long, val detailId: Long?) {
    val present: Boolean get() = detailId != null
}

private fun SQLiteDatabase.installAutomationReceipts() {
    if (hasAutomationTable(RECEIPT_TABLE)) return
    // The single-column detail FK marks a receipt absent without clearing its app or source.
    execSQL("""CREATE TABLE IF NOT EXISTS $RECEIPT_TABLE (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        revision INTEGER NOT NULL,
        child_id INTEGER NOT NULL,
        detail_id INTEGER UNIQUE REFERENCES linked_details(id) ON DELETE SET NULL,
        UNIQUE(app_id,child_id),
        FOREIGN KEY (app_id,revision) REFERENCES revisions(app_id,revision) ON DELETE CASCADE,
        FOREIGN KEY (app_id,child_id) REFERENCES linked_rows(app_id,id) ON DELETE CASCADE)""")
    execSQL("CREATE INDEX IF NOT EXISTS linked_automation_receipts_app ON $RECEIPT_TABLE(app_id,id)")
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_automation_receipt_scope BEFORE INSERT ON $RECEIPT_TABLE
        WHEN NOT EXISTS (SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.child_id AND parent_id IS NOT NULL)
        OR (NEW.detail_id IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM linked_details WHERE app_id=NEW.app_id AND id=NEW.detail_id AND parent_id=NEW.child_id))
        BEGIN SELECT RAISE(ABORT,'Invalid automation receipt'); END""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_automation_receipt_identity BEFORE UPDATE ON $RECEIPT_TABLE
        WHEN OLD.id IS NOT NEW.id OR OLD.app_id IS NOT NEW.app_id OR OLD.revision IS NOT NEW.revision
        OR OLD.child_id IS NOT NEW.child_id OR (NEW.detail_id IS NOT NULL AND NEW.detail_id IS NOT OLD.detail_id)
        BEGIN SELECT RAISE(ABORT,'Automation receipt identity cannot change'); END""")
}

private fun SQLiteDatabase.hasAutomationTable(table: String): Boolean = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table),
).use { it.moveToFirst() }

internal fun SQLiteDatabase.automatedBefore(appId: Long, childId: Long): Boolean = hasAutomationTable(RECEIPT_TABLE) &&
    rawQuery("SELECT 1 FROM $RECEIPT_TABLE WHERE app_id=? AND child_id=?",
        arrayOf(appId.toString(), childId.toString())).use { it.moveToFirst() }

internal fun SQLiteDatabase.recordAutomation(app: SavedApp, childId: Long, detailId: Long) {
    check(inTransaction())
    require(currentAutomationAccess(app).allowed) { ACCESS_CHANGED }
    insertAutomationReceipt(app.id, app.revision, childId, detailId)
}

internal fun SQLiteDatabase.restoreAutomationReceipt(appId: Long, revision: Int, childId: Long, detailId: Long?) {
    check(inTransaction())
    insertAutomationReceipt(appId, revision, childId, detailId)
}

private fun SQLiteDatabase.insertAutomationReceipt(appId: Long, revision: Int, childId: Long, detailId: Long?) {
    require(appId > 0 && revision > 0 && childId > 0 && (detailId == null || detailId > 0)) { "Invalid automation receipt." }
    installAutomationReceipts()
    insertOrThrow(RECEIPT_TABLE, null, ContentValues().apply {
        put("app_id", appId)
        put("revision", revision)
        put("child_id", childId)
        put("detail_id", detailId)
    })
}

internal fun AppStore.automationReceipts(app: SavedApp, offset: Int): List<AutomationReceipt> =
    forDesign(app.design(), writing = false) {
        require(app.definition.linked != null && recordVersion(app.id) == app.recordVersion) { ACCESS_CHANGED }
        require(offset in 0..MAX_LINKED_CHILDREN && offset % LINKED_PAGE_SIZE == 0) { "Check the page number." }
        if (!hasAutomationTable(RECEIPT_TABLE)) return@forDesign emptyList()
        rawQuery("SELECT revision,child_id,detail_id FROM $RECEIPT_TABLE WHERE app_id=? ORDER BY id DESC LIMIT ? OFFSET ?",
            arrayOf(app.id.toString(), LINKED_PAGE_SIZE.toString(), offset.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.automationReceipt()) }
        }
    }

internal fun SQLiteDatabase.captureAutomationReceipts(appId: Long): Map<Long, AutomationReceipt> {
    if (!hasAutomationTable(RECEIPT_TABLE)) return emptyMap()
    return rawQuery("SELECT revision,child_id,detail_id FROM $RECEIPT_TABLE WHERE app_id=? ORDER BY id",
        arrayOf(appId.toString())).use { rows ->
        buildMap {
            while (rows.moveToNext()) {
                check(size < MAX_LINKED_CHILDREN)
                val receipt = rows.automationReceipt()
                put(receipt.childId, receipt)
            }
        }
    }
}

private fun Cursor.automationReceipt(): AutomationReceipt {
    val detail = if (isNull(2)) null else getLong(2)
    return AutomationReceipt(getInt(0), getLong(1), detail)
}
