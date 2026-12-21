package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

/** Position order matches the flattened LinkedGroup tree, not global child ID order. */
internal fun SQLiteDatabase.linkedRowIds(appId: Long, screen: Int): List<Long> {
    require(screen in 0..2)
    val table = if (screen == 2) "linked_details" else "linked_rows"
    val exists = rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table)).use { it.moveToFirst() }
    if (!exists) return emptyList()
    val sql = when (screen) {
        0 -> "SELECT id FROM linked_rows WHERE app_id=? AND parent_id IS NULL ORDER BY id"
        1 -> "SELECT id FROM linked_rows WHERE app_id=? AND parent_id IS NOT NULL ORDER BY parent_id,id"
        else -> """SELECT d.id FROM linked_details d JOIN linked_rows c ON c.app_id=d.app_id AND c.id=d.parent_id
            JOIN linked_rows p ON p.app_id=c.app_id AND p.id=c.parent_id
            WHERE d.app_id=? ORDER BY p.id,c.id,d.id"""
    }
    return rawQuery(sql, arrayOf(appId.toString())).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getLong(0)) }
    }
}

internal fun validateRelatedArchive(spec: LinkedSpec, groups: List<LinkedGroup>, screens: List<List<ArchivedRelated>>) {
    require(screens.size == spec.related.size && screens.size <= 3) { BAD_ARCHIVE }
    val counts = mutableListOf(groups.size, groups.sumOf { it.children.size }, groups.detailCount().toInt())
    for ((index, definition) in spec.related.withIndex()) {
        require(definition.owner in 0 until index + 3 && (definition.owner != 2 || spec.details != null)) { BAD_ARCHIVE }
        val rows = screens[index]
        require(rows.size <= MAX_RELATED_ROWS) { BAD_ARCHIVE }
        for (row in rows) {
            require(row.owner in 1..counts[definition.owner]) { BAD_ARCHIVE }
            require(normalizeRecord(definition.fields, row.values) == row.values) { BAD_ARCHIVE }
            definition.value(row.values)
        }
        counts.add(rows.size)
    }
}

/** Capture IDs only within this transaction; the resulting archive contains positions and values. */
internal fun SQLiteDatabase.captureRelated(appId: Long, spec: LinkedSpec): List<List<ArchivedRelated>> {
    if (spec.related.isEmpty()) {
        check(relatedCount(appId) == 0)
        return emptyList()
    }
    val ids = (0..2).map { linkedRowIds(appId, it) }.toMutableList()
    val result = spec.related.mapIndexed { index, screen ->
        require(screen.owner in 0 until index + 3 && (screen.owner != 2 || spec.details != null)) { BAD_ARCHIVE }
        val ownerIds = ids[screen.owner]
        val positions = ownerIds.withIndex().associate { it.value to it.index + 1 }
        check(positions.size == ownerIds.size)
        val rows = relatedRows(appId, spec, index + 3)
        require(rows.size <= MAX_RELATED_ROWS) { BAD_ARCHIVE }
        val currentIds = rows.map { it.second.id }
        check(currentIds.distinct().size == currentIds.size)
        ids.add(currentIds)
        rows.map { (owner, row) ->
            require(owner.screen == screen.owner) { BAD_ARCHIVE }
            val position = requireNotNull(positions[owner.id]) { BAD_ARCHIVE }
            require(normalizeRecord(screen.fields, row.values) == row.values) { BAD_ARCHIVE }
            screen.value(row.values)
            ArchivedRelated(position, row.values)
        }
    }
    check(relatedCount(appId) == result.sumOf { it.size })
    return result
}

/** Base records already exist; translate every archive position to the new database's IDs. */
internal fun SQLiteDatabase.restoreRelated(appId: Long, spec: LinkedSpec, groups: List<LinkedGroup>, screens: List<List<ArchivedRelated>>) {
    validateRelatedArchive(spec, groups, screens)
    if (screens.isEmpty()) return
    ensureRelated(appId, spec)
    val ids = (0..2).map { linkedRowIds(appId, it) }.toMutableList()
    for ((index, screen) in spec.related.withIndex()) {
        val ownerIds = ids[screen.owner]
        ids.add(screens[index].map { row ->
            insertRelated(appId, spec, index + 3, RelatedOwner(screen.owner, ownerIds[row.owner - 1]), row.values)
        })
    }
}
