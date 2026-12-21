package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.Collections

private const val REFERENCE_CHANGED = "The linked records changed. Review the reference again."

internal fun SQLiteDatabase.installLinkedReferences() {
    check(inTransaction())
    // NO ACTION on the target protects it at statement end. A whole-app delete also removes the source.
    execSQL("""CREATE TABLE IF NOT EXISTS linked_references (
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        child_id INTEGER NOT NULL,
        target_id INTEGER NOT NULL,
        PRIMARY KEY (app_id,child_id),
        FOREIGN KEY (app_id,child_id) REFERENCES linked_rows(app_id,id) ON DELETE CASCADE,
        FOREIGN KEY (app_id,target_id) REFERENCES linked_rows(app_id,id))""")
    execSQL("CREATE INDEX IF NOT EXISTS linked_references_target ON linked_references(app_id,target_id)")
    for (event in listOf("INSERT", "UPDATE")) {
        execSQL("""CREATE TRIGGER IF NOT EXISTS linked_references_check_$event BEFORE $event ON linked_references
            WHEN NOT EXISTS (
                SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.child_id AND parent_id<>NEW.target_id
            ) OR NOT EXISTS (
                SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.target_id AND parent_id IS NULL
            ) BEGIN SELECT RAISE(ABORT, 'Invalid linked reference'); END""")
    }
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_references_identity
        BEFORE UPDATE OF app_id,child_id ON linked_references
        WHEN OLD.app_id IS NOT NEW.app_id OR OLD.child_id IS NOT NEW.child_id
        BEGIN SELECT RAISE(ABORT, 'Linked reference source cannot change'); END""")
    for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
        execSQL("""CREATE TRIGGER IF NOT EXISTS linked_references_version_$event AFTER $event ON linked_references
            BEGIN UPDATE apps SET record_version=record_version+1 WHERE id=$row.app_id; END""")
    }
}

internal fun SQLiteDatabase.linkedReferences(appId: Long): Map<Long, Long> = rawQuery(
    "SELECT child_id,target_id FROM linked_references WHERE app_id=? ORDER BY child_id", arrayOf(appId.toString()),
).use { rows ->
    buildMap {
        while (rows.moveToNext()) {
            check(size < MAX_LINKED_CHILDREN)
            put(rows.getLong(0), rows.getLong(1))
        }
    }
}

internal fun SQLiteDatabase.insertLinkedReference(appId: Long, childId: Long, targetId: Long) {
    check(inTransaction())
    insertOrThrow("linked_references", null, ContentValues().apply {
        put("app_id", appId)
        put("child_id", childId)
        put("target_id", targetId)
    })
}

/** Resolve the visible page by record ID. Duplicate display names never imply a relationship. */
internal fun SQLiteDatabase.referenceTargets(
    appId: Long, spec: LinkedSpec, ids: List<Long>,
): Map<Long, LinkedRow> {
    require(ids.size in 1..LINKED_PAGE_SIZE)
    val args = arrayOf(appId.toString()) + ids.map(Long::toString)
    val markers = ids.joinToString(",") { "?" }
    return rawQuery("""SELECT l.child_id,p.id,p.payload FROM linked_references l
        JOIN linked_rows p ON p.app_id=l.app_id AND p.id=l.target_id AND p.parent_id IS NULL
        WHERE l.app_id=? AND l.child_id IN ($markers)""", args).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) put(cursor.getLong(0),
                LinkedRow(cursor.getLong(1), decodeLinked(spec.parentFields, cursor.getString(2))))
        }
    }
}

internal fun SQLiteDatabase.incomingCounts(appId: Long, ids: List<Long>): Map<Long, Int> {
    require(ids.size in 1..LINKED_PAGE_SIZE)
    val markers = ids.joinToString(",") { "?" }
    return rawQuery("""SELECT target_id, count(*) FROM linked_references
        WHERE app_id=? AND target_id IN ($markers) GROUP BY target_id""",
        arrayOf(appId.toString()) + ids.map(Long::toString)).use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getInt(1)) }
    }
}

internal fun SQLiteDatabase.requireNoLinkedReferences(appId: Long, targetId: Long? = null) {
    val args = arrayOf(appId.toString())
    val filter = if (targetId == null) "" else " AND target_id=?"
    require(rawQuery("SELECT 1 FROM linked_references WHERE app_id=?$filter LIMIT 1",
        if (targetId == null) args else args + targetId.toString()).use { !it.moveToFirst() }) {
        if (targetId == null) "Remove the existing links before changing this role."
        else "Remove the links to this record before deleting it."
    }
}

internal class LinkedReferenceReview private constructor(
    private val issuer: AppStore,
    val app: SavedApp,
    val owner: Long,
    val child: LinkedRow,
    val before: LinkedRow?,
    val target: LinkedRow?,
) {
    fun apply(store: AppStore): SavedApp {
        require(store === issuer) { REFERENCE_CHANGED }
        return store.forDesign(app.design(), writing = true) {
            val verified = checked(store, this, app, owner, child, target)
            require(verified.before == before) { REFERENCE_CHANGED }
            require(app.recordVersion in 0L until Long.MAX_VALUE) { "This app has reached its record version limit." }
            val args = arrayOf(app.id.toString(), child.id.toString())
            when {
                target == null -> check(delete("linked_references", "app_id=? AND child_id=?", args) == 1)
                before == null -> insertLinkedReference(app.id, child.id, target.id)
                else -> check(update("linked_references", ContentValues().apply { put("target_id", target.id) },
                    "app_id=? AND child_id=?", args) == 1)
            }
            val db = this
            with(store) { db.current(app.id, app.revision) }.also { updated ->
                check(updated.recordVersion == app.recordVersion + 1 && updated.linkedCounts == app.linkedCounts)
            }
        }
    }

    companion object {
        fun read(store: AppStore, app: SavedApp, owner: Long, child: LinkedRow, target: LinkedRow?): LinkedReferenceReview =
            store.forDesign(app.design(), writing = false) { checked(store, this, app, owner, child, target) }

        private fun checked(store: AppStore, db: SQLiteDatabase, app: SavedApp, owner: Long, child: LinkedRow,
            target: LinkedRow?): LinkedReferenceReview = with(db) {
            val spec = requireNotNull(app.definition.linked) { "Select a linked records app." }
            require(spec.reference != null) { "Add a reference role before linking a record." }
            require(recordVersion(app.id) == app.recordVersion) { REFERENCE_CHANGED }
            val actualChild = referenceRow(app.id, child.id, spec.childFields, owner)
            require(actualChild == child) { REFERENCE_CHANGED }
            val actualTarget = target?.let {
                require(it.id != owner) { "Choose a different record from the original owner." }
                referenceRow(app.id, it.id, spec.parentFields).also { current -> require(current == it) { REFERENCE_CHANGED } }
            }
            val beforeId = rawQuery("SELECT target_id FROM linked_references WHERE app_id=? AND child_id=?",
                arrayOf(app.id.toString(), child.id.toString())).use { if (it.moveToFirst()) it.getLong(0) else null }
            require(beforeId != actualTarget?.id) { "Choose a different reference." }
            val before = beforeId?.let { referenceRow(app.id, it, spec.parentFields) }
            LinkedReferenceReview(store, app, owner, actualChild, before, actualTarget)
        }
    }
}

internal fun AppStore.reviewLinkedReference(app: SavedApp, owner: Long, child: LinkedRow, target: LinkedRow?) =
    LinkedReferenceReview.read(this, app, owner, child, target)

internal fun AppStore.applyLinkedReference(review: LinkedReferenceReview): SavedApp = review.apply(this)

internal data class IncomingLink(val owner: LinkedRow, val child: LinkedRow)

internal fun AppStore.incomingLinks(app: SavedApp, target: LinkedRow, offset: Int): List<IncomingLink> =
    forDesign(app.design(), writing = false) {
        val spec = requireNotNull(app.definition.linked)
        require(spec.reference != null && recordVersion(app.id) == app.recordVersion) { REFERENCE_CHANGED }
        require(offset in 0..MAX_LINKED_CHILDREN && offset % LINKED_PAGE_SIZE == 0)
        require(referenceRow(app.id, target.id, spec.parentFields) == target) { REFERENCE_CHANGED }
        rawQuery("""SELECT p.id,p.payload,c.id,c.payload FROM linked_references l
            JOIN linked_rows c ON c.app_id=l.app_id AND c.id=l.child_id
            JOIN linked_rows p ON p.app_id=c.app_id AND p.id=c.parent_id
            WHERE l.app_id=? AND l.target_id=? ORDER BY l.child_id LIMIT ? OFFSET ?""",
            arrayOf(app.id.toString(), target.id.toString(), LINKED_PAGE_SIZE.toString(), offset.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(IncomingLink(
                    LinkedRow(cursor.getLong(0), decodeLinked(spec.parentFields, cursor.getString(1))),
                    LinkedRow(cursor.getLong(2), decodeLinked(spec.childFields, cursor.getString(3))),
                ))
            }
        }
    }

private fun SQLiteDatabase.referenceRow(appId: Long, id: Long, fields: List<RecordField>, owner: Long? = null): LinkedRow {
    val args = arrayOf(appId.toString(), id.toString())
    val scope = if (owner == null) "parent_id IS NULL" else "parent_id=?"
    return rawQuery("SELECT payload FROM linked_rows WHERE app_id=? AND id=? AND $scope",
        if (owner == null) args else args + owner.toString()).use { row ->
        require(id > 0 && row.moveToFirst()) { REFERENCE_CHANGED }
        LinkedRow(id, Collections.unmodifiableMap(decodeLinked(fields, row.getString(0))))
    }
}
