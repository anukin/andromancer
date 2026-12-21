package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.util.Collections

internal data class RelatedOwner(val screen: Int, val id: Long)

private const val RELATED_CHANGED = "The app or its related records changed. Review the record again."
private const val RELATED_OWNER = "Choose an owner from this app and screen."
private const val RELATED_FULL = "This related screen is full."
private const val RELATED_OWNER_ID = "COALESCE(legacy_owner_id,detail_owner_id,extra_owner_id)"

private val RelatedOwner.column get() = when (screen) {
    0, 1 -> "legacy_owner_id"
    2 -> "detail_owner_id"
    else -> "extra_owner_id"
}

private class RelatedScope(appId: Long, screen: Int, owner: RelatedOwner) {
    val where = "app_id=? AND screen=? AND owner_screen=? AND ${owner.column}=?"
    val args = arrayOf(appId.toString(), screen.toString(), owner.screen.toString(), owner.id.toString())
}

private fun SQLiteDatabase.relatedScope(appId: Long, spec: LinkedSpec, screen: Int, owner: RelatedOwner): RelatedScreen {
    val definition = spec.relatedScreen(screen)
    require(owner.screen == definition.owner) { RELATED_OWNER }
    checkRelatedOwner(appId, spec, owner)
    require(rawQuery("SELECT 1 FROM related_screens WHERE app_id=? AND screen=? AND owner_screen=?",
        arrayOf(appId.toString(), screen.toString(), owner.screen.toString())).use { it.moveToFirst() }) { RELATED_CHANGED }
    return definition
}

/** All links in the owner chain must be present for the same app and at the declared screens. */
private fun SQLiteDatabase.checkRelatedOwner(appId: Long, spec: LinkedSpec, owner: RelatedOwner) {
    require(owner.id > 0) { RELATED_OWNER }
    val binds = arrayOf(appId.toString(), owner.id.toString())
    val legacy = when (owner.screen) {
        0 -> "SELECT 1 FROM linked_rows WHERE app_id=? AND id=? AND parent_id IS NULL"
        1 -> """SELECT 1 FROM linked_rows row JOIN linked_rows parent
            ON parent.app_id=row.app_id AND parent.id=row.parent_id AND parent.parent_id IS NULL
            WHERE row.app_id=? AND row.id=?"""
        2 -> {
            require(spec.details != null) { RELATED_OWNER }
            """SELECT 1 FROM linked_details detail JOIN linked_rows child
                ON child.app_id=detail.app_id AND child.id=detail.parent_id JOIN linked_rows parent
                ON parent.app_id=child.app_id AND parent.id=child.parent_id AND parent.parent_id IS NULL
                WHERE detail.app_id=? AND detail.id=?"""
        }
        else -> null
    }
    if (legacy != null) {
        require(rawQuery(legacy, binds).use { it.moveToFirst() }) { RELATED_OWNER }
        return
    }
    val expected = spec.relatedScreen(owner.screen).owner
    val parent = rawQuery("SELECT owner_screen,$RELATED_OWNER_ID FROM related_rows WHERE app_id=? AND id=? AND screen=?",
        binds + owner.screen.toString()).use { cursor ->
        require(cursor.moveToFirst() && cursor.getInt(0) == expected && !cursor.isNull(1)) { RELATED_OWNER }
        RelatedOwner(expected, cursor.getLong(1))
    }
    checkRelatedOwner(appId, spec, parent)
}

internal fun SQLiteDatabase.relatedCount(appId: Long): Int {
    if (!hasRelatedStorage()) return 0
    return rawQuery("SELECT count(*) FROM related_rows WHERE app_id=? GROUP BY screen", arrayOf(appId.toString())).use { rows ->
        var total = 0
        while (rows.moveToNext()) total += rows.getInt(0).also { check(it in 1..MAX_RELATED_ROWS) }
        total
    }
}

internal fun SQLiteDatabase.requireNoRelatedChildren(appId: Long, owner: RelatedOwner) {
    if (!hasRelatedStorage()) return
    require(!rawQuery("SELECT 1 FROM related_rows WHERE app_id=? AND owner_screen=? AND ${owner.column}=? LIMIT 1",
        arrayOf(appId.toString(), owner.screen.toString(), owner.id.toString())).use { it.moveToFirst() }) {
        "Remove the related records before deleting their owner."
    }
}

internal fun AppStore.relatedPage(app: SavedApp, screen: Int, owner: RelatedOwner, offset: Int): LinkedPage =
    forDesign(app.design(), false) {
        require(offset in 0..MAX_RELATED_ROWS && offset % LINKED_PAGE_SIZE == 0) { "Check the page number." }
        require(recordVersion(app.id) == app.recordVersion) { RELATED_CHANGED }
        val definition = relatedScope(app.id, requireNotNull(app.definition.linked), screen, owner)
        val scope = RelatedScope(app.id, screen, owner)
        val rows = rawQuery("SELECT id,payload FROM related_rows WHERE ${scope.where} ORDER BY id LIMIT ? OFFSET ?",
            scope.args + arrayOf(LINKED_PAGE_SIZE.toString(), offset.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(LinkedRow(cursor.getLong(0), decodeLinked(definition.fields, cursor.getString(1))))
            }
        }
        if (definition.formula == null) return@forDesign LinkedPage(rows, relatedSize(scope.where, scope.args), null)
        rawQuery("SELECT amount FROM related_rows WHERE ${scope.where}", scope.args).use { amounts ->
            var total = BigDecimal("0.00")
            var count = 0
            while (amounts.moveToNext()) {
                check(++count <= MAX_RELATED_ROWS)
                val raw = requireNotNull(amounts.getString(0))
                val amount = BigDecimal(raw)
                check(amount.scale() == 2 && amount.toPlainString() == raw)
                total = total.add(amount)
            }
            LinkedPage(rows, count, total.toPlainString())
        }
    }

/** Copies have no issuer and cannot authorize a write, even when their data is identical. */
internal data class RelatedReview(
    val app: SavedApp,
    val screen: Int,
    val owner: RelatedOwner,
    val before: LinkedRow?,
    val values: Record?,
    val amount: String?,
) {
    private var issuer: AppStore? = null

    internal fun checkIssuer(store: AppStore) = require(issuer === store) { RELATED_CHANGED }

    companion object {
        internal fun read(store: AppStore, app: SavedApp, screen: Int, owner: RelatedOwner, before: LinkedRow?, values: Record?) =
            store.forDesign(app.design(), false) {
                checkedRelatedReview(app, screen, owner, before, values).also { it.issuer = store }
            }
    }
}

internal fun AppStore.reviewRelated(app: SavedApp, screen: Int, owner: RelatedOwner, before: LinkedRow?, values: Record?): RelatedReview =
    RelatedReview.read(this, app, screen, owner, before, values)

private fun SQLiteDatabase.checkedRelatedReview(
    app: SavedApp, screen: Int, owner: RelatedOwner, before: LinkedRow?, values: Record?,
): RelatedReview {
    require(recordVersion(app.id) == app.recordVersion) { RELATED_CHANGED }
    require(before != null || values != null) { "Select a related record to remove." }
    val definition = relatedScope(app.id, requireNotNull(app.definition.linked), screen, owner)
    val scope = RelatedScope(app.id, screen, owner)
    val original = before?.let { it.copy(values = Collections.unmodifiableMap(it.values.toMap())) }
    if (original != null) require(original.id > 0 && rawQuery(
        "SELECT payload FROM related_rows WHERE ${scope.where} AND id=?", scope.args + original.id.toString(),
    ).use { it.moveToFirst() && decodeLinked(definition.fields, it.getString(0)) == original.values }) { RELATED_CHANGED }
    if (values == null) requireNoRelatedChildren(app.id, RelatedOwner(screen, requireNotNull(original).id))
    if (original == null) requireRelatedCapacity(app.id, screen)
    val normalized = values?.let { Collections.unmodifiableMap(normalizeRecord(definition.fields, it)) }
    return RelatedReview(app, screen, owner, original, normalized, normalized?.let(definition::value))
}

internal fun AppStore.applyRelated(review: RelatedReview): SavedApp = forDesign(review.app.design(), true) {
    review.checkIssuer(this@applyRelated)
    val (app, screen, owner, before, values, amount) = review
    require(checkedRelatedReview(app, screen, owner, before, values) == review) { RELATED_CHANGED }
    if (before?.values != values) {
        require(app.recordVersion in 0L until Long.MAX_VALUE) { "This app has reached its record version limit." }
        val scope = RelatedScope(app.id, screen, owner)
        when {
            before == null -> writeRelated(app.id, screen, owner, requireNotNull(values), amount)
            values == null -> check(delete("related_rows", "${scope.where} AND id=?", scope.args + before.id.toString()) == 1)
            else -> check(update("related_rows", relatedPayload(values, amount), "${scope.where} AND id=?",
                scope.args + before.id.toString()) == 1)
        }
    }
    val db = this
    with(this@applyRelated) { db.current(app.id, app.revision) }
}

internal fun SQLiteDatabase.relatedRows(appId: Long, spec: LinkedSpec, screen: Int): List<Pair<RelatedOwner, LinkedRow>> {
    if (!hasRelatedStorage()) return emptyList()
    checkLinkedArchiveTarget(appId, spec)
    val definition = spec.relatedScreen(screen)
    val rows = rawQuery("SELECT owner_screen,$RELATED_OWNER_ID,id,payload,amount FROM related_rows " +
        "WHERE app_id=? AND screen=? ORDER BY id LIMIT ?", arrayOf(appId.toString(), screen.toString(),
            (MAX_RELATED_ROWS + 1).toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                check(size < MAX_RELATED_ROWS && cursor.getInt(0) == definition.owner && !cursor.isNull(1))
                val values = decodeLinked(definition.fields, cursor.getString(3))
                check(definition.value(values) == cursor.getString(4))
                add(RelatedOwner(cursor.getInt(0), cursor.getLong(1)) to LinkedRow(cursor.getLong(2), values))
            }
        }
    }
    rows.map { it.first }.distinct().forEach { checkRelatedOwner(appId, spec, it) }
    return rows
}

internal fun SQLiteDatabase.insertRelated(appId: Long, spec: LinkedSpec, screen: Int, owner: RelatedOwner, values: Record): Long {
    checkLinkedArchiveTarget(appId, spec)
    val definition = relatedScope(appId, spec, screen, owner)
    requireRelatedCapacity(appId, screen)
    require(recordVersion(appId) in 0L until Long.MAX_VALUE) { "This app has reached its record version limit." }
    val normalized = normalizeRecord(definition.fields, values)
    return writeRelated(appId, screen, owner, normalized, definition.value(normalized))
}

private fun SQLiteDatabase.requireRelatedCapacity(appId: Long, screen: Int) {
    require(relatedSize("app_id=? AND screen=?", arrayOf(appId.toString(), screen.toString())) < MAX_RELATED_ROWS) { RELATED_FULL }
}

private fun SQLiteDatabase.relatedSize(where: String, args: Array<String>): Int =
    rawQuery("SELECT count(*) FROM related_rows WHERE $where", args).use { rows ->
        check(rows.moveToFirst())
        rows.getInt(0).also { check(it in 0..MAX_RELATED_ROWS) }
    }

private fun relatedPayload(values: Record, amount: String?) = ContentValues().apply {
    put("payload", encodeRecords(listOf(values)))
    put("amount", amount)
}

private fun SQLiteDatabase.writeRelated(appId: Long, screen: Int, owner: RelatedOwner, values: Record, amount: String?): Long =
    insertOrThrow("related_rows", null, relatedPayload(values, amount).apply {
        put("app_id", appId)
        put("screen", screen)
        put("owner_screen", owner.screen)
        put(owner.column, owner.id)
    })
