package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal

internal data class LinkedBalance(val left: String, val right: String, val result: String)

/** Evaluate only the visible row IDs. Each side is aggregated independently to avoid join fan-out. */
internal fun SQLiteDatabase.linkedBalances(
    appId: Long, spec: LinkedSpec, ids: List<Long>, perChild: Boolean,
): Map<Long, LinkedBalance> {
    val rollup = spec.rollup ?: return emptyMap()
    if (ids.isEmpty()) return emptyMap()
    require(ids.size <= LINKED_PAGE_SIZE && ids.distinct().size == ids.size && ids.all { it > 0 }) {
        "Choose one visible page of linked records."
    }
    rollup.checked(spec)

    val hasParent = rollup.left.level == LinkedLevel.PARENTS || rollup.right.level == LinkedLevel.PARENTS
    if (perChild && hasParent) return emptyMap()
    val keys = if (hasParent || !perChild) {
        parentRows(appId, ids, spec).keys.toList()
    } else {
        childRows(appId, ids, spec.childFields).keys.toList()
    }
    if (keys.isEmpty()) return emptyMap()

    val left = termValues(appId, spec, rollup.left, keys, perChild && !hasParent)
    val right = termValues(appId, spec, rollup.right, keys, perChild && !hasParent)
    return keys.associateWith { id ->
        val a = left.getValue(id)
        val b = right.getValue(id)
        val result = if (rollup.subtract) a.subtract(b) else a.add(b)
        LinkedBalance(money(a), money(b), money(result))
    }
}

private fun SQLiteDatabase.termValues(
    appId: Long,
    spec: LinkedSpec,
    term: LinkedTerm,
    keys: List<Long>,
    perChild: Boolean,
): Map<Long, BigDecimal> = when (term.level) {
    LinkedLevel.PARENTS -> parentRows(appId, keys, spec).mapValues { (_, row) -> decimal(row.getValue(term.field)) }
    LinkedLevel.CHILDREN -> if (perChild) {
        childRows(appId, keys, spec.childFields).mapValues { (_, row) -> decimal(row.getValue(term.field)) }
    } else sumChildren(appId, keys, term.field, spec.childFields)
    LinkedLevel.DETAILS -> if (perChild) {
        sumDetailsByChild(appId, keys, term.field, requireNotNull(spec.details).fields)
    } else sumDetailsByParent(appId, keys, term.field, requireNotNull(spec.details).fields)
}

private fun SQLiteDatabase.parentRows(appId: Long, ids: List<Long>, spec: LinkedSpec): Map<Long, Record> =
    rowsByIds("linked_rows", appId, ids, spec.parentFields, parentsOnly = true)

private fun SQLiteDatabase.childRows(appId: Long, ids: List<Long>, fields: List<RecordField>): Map<Long, Record> =
    rowsByIds("linked_rows", appId, ids, fields, parentsOnly = false)

private fun SQLiteDatabase.rowsByIds(
    table: String, appId: Long, ids: List<Long>, fields: List<RecordField>, parentsOnly: Boolean,
): Map<Long, Record> {
    val marks = placeholders(ids.size)
    val parentClause = if (parentsOnly) " AND parent_id IS NULL" else " AND parent_id IS NOT NULL"
    return rawQuery("SELECT id,payload FROM $table WHERE app_id=? AND id IN ($marks)$parentClause",
        arrayOf(appId.toString()) + ids.map(Long::toString).toTypedArray()).use { rows ->
        buildMap {
            while (rows.moveToNext()) put(rows.getLong(0), decodeLinked(fields, rows.getString(1)))
        }
    }.also { result ->
        require(result.keys == ids.toSet()) { "Linked records changed. Reopen this page." }
    }
}

private fun SQLiteDatabase.sumChildren(
    appId: Long, parentIds: List<Long>, field: String, fields: List<RecordField>,
): Map<Long, BigDecimal> {
    val marks = placeholders(parentIds.size)
    return rawQuery("SELECT parent_id,payload FROM linked_rows WHERE app_id=? AND parent_id IN ($marks)",
        arrayOf(appId.toString()) + parentIds.map(Long::toString).toTypedArray()).use { rows ->
        val sums = parentIds.associateWith { BigDecimal.ZERO }.toMutableMap()
        var count = 0
        while (rows.moveToNext()) {
            check(++count <= MAX_LINKED_CHILDREN)
            val owner = rows.getLong(0)
            val record = decodeLinked(fields, rows.getString(1))
            sums[owner] = sums.getValue(owner).add(decimal(record.getValue(field)))
        }
        sums
    }
}

private fun SQLiteDatabase.sumDetailsByParent(
    appId: Long, parentIds: List<Long>, field: String, detailFields: List<RecordField>,
): Map<Long, BigDecimal> {
    val marks = placeholders(parentIds.size)
    return rawQuery(
        """SELECT child.parent_id,detail.payload FROM linked_details detail
           JOIN linked_rows child ON child.app_id=detail.app_id AND child.id=detail.parent_id
           WHERE detail.app_id=? AND child.parent_id IN ($marks)""",
        arrayOf(appId.toString()) + parentIds.map(Long::toString).toTypedArray()).use { rows ->
        val sums = parentIds.associateWith { BigDecimal.ZERO }.toMutableMap()
        var count = 0
        while (rows.moveToNext()) {
            check(++count <= MAX_LINKED_DETAILS)
            val owner = rows.getLong(0)
            val record = decodeLinked(detailFields, rows.getString(1))
            sums[owner] = sums.getValue(owner).add(decimal(record.getValue(field)))
        }
        sums
    }
}

private fun SQLiteDatabase.sumDetailsByChild(
    appId: Long, childIds: List<Long>, field: String, fields: List<RecordField>,
): Map<Long, BigDecimal> {
    val marks = placeholders(childIds.size)
    return rawQuery("SELECT parent_id,payload FROM linked_details WHERE app_id=? AND parent_id IN ($marks)",
        arrayOf(appId.toString()) + childIds.map(Long::toString).toTypedArray()).use { rows ->
        val sums = childIds.associateWith { BigDecimal.ZERO }.toMutableMap()
        var count = 0
        while (rows.moveToNext()) {
            check(++count <= MAX_LINKED_DETAILS)
            val owner = rows.getLong(0)
            val record = decodeLinked(fields, rows.getString(1))
            sums[owner] = sums.getValue(owner).add(decimal(record.getValue(field)))
        }
        sums
    }
}

private fun placeholders(count: Int) = List(count) { "?" }.joinToString(",")
private fun decimal(value: String) = value.toBigDecimal()
private fun money(value: BigDecimal) = value.setScale(2).toPlainString()
