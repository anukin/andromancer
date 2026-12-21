package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal

internal data class LinkedRow(val id: Long, val values: Record)
internal data class LinkedSummary(val count: Int, val total: String?)
internal data class LinkedPage(
    val rows: List<LinkedRow>,
    val count: Int,
    val total: String?,
    val summaries: Map<Long, LinkedSummary> = emptyMap(),
    val balances: Map<Long, LinkedBalance> = emptyMap(),
    val references: Map<Long, LinkedRow> = emptyMap(),
    val incoming: Map<Long, Int> = emptyMap(),
)
internal data class LinkedCounts(val parents: Int, val children: Int, val details: Int = 0, val related: Int = 0, val payments: Int = 0)
// All positions are one based. A zero detail records an output that was subsequently deleted.
internal data class ArchivedAutomation(val order: Int, val revision: Int, val child: Int, val detail: Int)
internal data class LinkedGroup(
    val parent: Record,
    val children: List<Record>,
    // For three screens, one list per child in the same order, including empty lists.
    val details: List<List<Record>> = emptyList(),
    // One-based parent position, or zero for an unlinked child. Database IDs never leave the app.
    val references: List<Int> = emptyList(),
    val history: List<ArchivedAutomation> = emptyList(),
)

internal const val LINKED_PAGE_SIZE = 25
internal const val MAX_LINKED_PARENTS = 10_000
internal const val MAX_LINKED_CHILDREN = 10_000
private const val LINKED_CHANGED = "The linked records changed. Reopen the app before editing."
private const val LINKED_NOT_EMPTY = "Remove the child records before deleting their parent."

internal fun SQLiteDatabase.installLinkedRows() {
    execSQL("""CREATE TABLE IF NOT EXISTS linked_rows (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        parent_id INTEGER,
        payload TEXT NOT NULL,
        amount TEXT,
        UNIQUE(app_id,id),
        FOREIGN KEY (app_id,parent_id) REFERENCES linked_rows(app_id,id),
        CHECK(parent_id IS NOT NULL OR amount IS NULL))""")
    execSQL("CREATE INDEX IF NOT EXISTS linked_rows_scope ON linked_rows(app_id,parent_id,id)")
    // The foreign key restricts parent deletion at the end of the statement. App cascade
    // deletes both kinds of rows in that same statement.
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_rows_parent BEFORE INSERT ON linked_rows
        WHEN NEW.parent_id IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM linked_rows WHERE app_id=NEW.app_id AND id=NEW.parent_id AND parent_id IS NULL
        ) BEGIN SELECT RAISE(ABORT, 'Invalid linked parent'); END""")
    execSQL("""CREATE TRIGGER IF NOT EXISTS linked_rows_identity
        BEFORE UPDATE OF id,app_id,parent_id ON linked_rows
        WHEN old.id IS NOT new.id OR old.app_id IS NOT new.app_id OR old.parent_id IS NOT new.parent_id
        BEGIN SELECT RAISE(ABORT, 'Linked row identity cannot change'); END""")
    for ((event, row) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
        execSQL("""CREATE TRIGGER IF NOT EXISTS linked_rows_version_$event AFTER $event ON linked_rows
            BEGIN UPDATE apps SET record_version=record_version+1 WHERE id=$row.app_id; END""")
    }
}

internal fun SQLiteDatabase.linkedCounts(appId: Long, withDetails: Boolean? = null): LinkedCounts = rawQuery(
    """SELECT count(CASE WHEN parent_id IS NULL THEN 1 END),
              count(CASE WHEN parent_id IS NOT NULL THEN 1 END) FROM linked_rows WHERE app_id=?""",
    arrayOf(appId.toString()),
).use { rows ->
    check(rows.moveToFirst())
    LinkedCounts(rows.getInt(0), rows.getInt(1), linkedDetailCount(appId, withDetails), relatedCount(appId), paymentCount(appId)).also {
        check(it.parents in 0..MAX_LINKED_PARENTS && it.children in 0..MAX_LINKED_CHILDREN)
    }
}

private class LinkedScope(appId: Long, val parentId: Long?, val detail: Boolean = false) {
    val table = if (detail) "linked_details" else "linked_rows"
    val where = if (parentId == null) "app_id=? AND parent_id IS NULL" else "app_id=? AND parent_id=?"
    val args = if (parentId == null) arrayOf(appId.toString()) else arrayOf(appId.toString(), parentId.toString())
}

internal fun AppStore.linkedPage(app: SavedApp, parentId: Long?, offset: Int): LinkedPage =
    readLinkedPage(app, parentId, null, offset)

internal fun AppStore.linkedDetailPage(app: SavedApp, parentId: Long, childId: Long, offset: Int): LinkedPage =
    readLinkedPage(app, parentId, childId, offset)

private fun AppStore.readLinkedPage(app: SavedApp, parentId: Long?, childId: Long?, offset: Int): LinkedPage =
    forDesign(app.design(), false) {
        val spec = linkedWindow(app, parentId, childId)
        val scope = LinkedScope(app.id, childId ?: parentId, childId != null)
        val limit = if (scope.detail) MAX_LINKED_DETAILS else MAX_LINKED_CHILDREN
        require(offset in 0..limit && offset % LINKED_PAGE_SIZE == 0) { "Check the page number." }
        val fields = if (parentId == null) spec.parentFields else spec.childFields
        val rows = rawQuery(
            "SELECT id,payload FROM ${scope.table} WHERE ${scope.where} ORDER BY id LIMIT ? OFFSET ?",
            scope.args + arrayOf(LINKED_PAGE_SIZE.toString(), offset.toString()),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(LinkedRow(cursor.getLong(0), decodeLinked(fields, cursor.getString(1))))
            }
        }
        val summaries = when {
            parentId == null -> linkedSummaries(app.id, rows.map { it.id }, spec.formula != null, false)
            spec.details != null -> linkedSummaries(app.id, rows.map { it.id }, spec.details.formula != null, true)
            else -> emptyMap()
        }
        val page = if (parentId == null || spec.formula == null) LinkedPage(rows, linkedCount(scope), null, summaries)
        else rawQuery("SELECT amount FROM ${scope.table} WHERE ${scope.where} ORDER BY id", scope.args).use { amounts ->
            var total = BigDecimal("0.00")
            var count = 0
            while (amounts.moveToNext()) {
                check(++count <= limit)
                val amount = requireNotNull(amounts.getString(0))
                total = total.add(linkedDecimal(amount))
            }
            LinkedPage(rows, count, total.toPlainString(), summaries)
        }
        if (!spec.hasConnection || rows.isEmpty()) return@forDesign page
        val ids = rows.map { it.id }
        page.copy(
            balances = linkedBalances(app.id, spec, ids, parentId != null),
            references = if (spec.reference != null && parentId != null) referenceTargets(app.id, spec, ids) else emptyMap(),
            incoming = if (spec.reference != null && parentId == null) incomingCounts(app.id, ids) else emptyMap(),
        )
    }

/** Summarize only the visible parent IDs, without decoding or returning any child payload. */
private fun SQLiteDatabase.linkedSummaries(
    appId: Long, parentIds: List<Long>, withFormula: Boolean, details: Boolean,
): Map<Long, LinkedSummary> {
    if (parentIds.isEmpty()) return emptyMap()
    val table = if (details) "linked_details" else "linked_rows"
    val limit = if (details) MAX_LINKED_DETAILS else MAX_LINKED_CHILDREN
    check(parentIds.size <= LINKED_PAGE_SIZE)
    val placeholders = List(parentIds.size) { "?" }.joinToString(",")
    val scope = "app_id=? AND parent_id IN ($placeholders)"
    val args = (listOf(appId.toString()) + parentIds.map(Long::toString)).toTypedArray()
    val counts = mutableMapOf<Long, Int>()
    val totals = mutableMapOf<Long, BigDecimal>()
    if (withFormula) {
        rawQuery("SELECT parent_id,amount FROM $table WHERE $scope", args).use { rows ->
            var scanned = 0
            while (rows.moveToNext()) {
                check(++scanned <= limit)
                val id = rows.getLong(0)
                counts[id] = counts.getOrDefault(id, 0) + 1
                val amount = linkedDecimal(requireNotNull(rows.getString(1)))
                totals[id] = totals.getOrDefault(id, BigDecimal.ZERO).add(amount)
            }
        }
    } else {
        rawQuery("SELECT parent_id,count(*) FROM $table WHERE $scope GROUP BY parent_id", args).use { rows ->
            while (rows.moveToNext()) counts[rows.getLong(0)] = rows.getInt(1).also { check(it in 1..limit) }
        }
    }
    return parentIds.associateWith { id ->
        LinkedSummary(counts.getOrDefault(id, 0), if (withFormula) totals[id]?.toPlainString() ?: "0.00" else null)
    }
}

internal fun AppStore.putLinked(app: SavedApp, parentId: Long?, before: LinkedRow?, input: Record): SavedApp =
    writeLinked(app, parentId, null, before, input)

internal fun AppStore.putLinkedDetail(
    app: SavedApp, parentId: Long, childId: Long, before: LinkedRow?, input: Record,
): SavedApp = writeLinked(app, parentId, childId, before, input)

/** Count only matching siblings already saved before this record. Corrections never rewrite
 * later prices. Editing an unrelated field keeps the earlier agreement, even after a rule edit. */
private fun SQLiteDatabase.ruleResult(
    scope: LinkedScope, spec: LinkedSpec, before: LinkedRow?, values: Record,
): RuleResult {
    val rule = requireNotNull(spec.rule) { "Review the rule again." }
    if (before != null && rule.sourceFields.all { before.values.getValue(it) == values.getValue(it) } &&
        before.values.getValue(rule.condition.field).equals(values.getValue(rule.condition.field), ignoreCase = true)) {
        // A newer rule can be undefined for old values (for example, a zero divisor).
        // An unrelated correction starts and ends at the previously agreed amount.
        val agreed = before.values.getValue(rule.output)
        return RuleResult(agreed, agreed, null, false, retained = true)
    }
    var matched = 0
    if (rule.condition.matches(spec.childFields, values)) {
        val earlier = if (before == null) "" else " AND id<?"
        val args = if (before == null) scope.args else scope.args + before.id.toString()
        rawQuery("SELECT payload FROM ${scope.table} WHERE ${scope.where}$earlier", args).use { rows ->
            check(rows.count <= MAX_LINKED_CHILDREN)
            while (rows.moveToNext()) {
                val row = decodeLinked(spec.childFields, rows.getString(0))
                if (rule.condition.matches(spec.childFields, row)) matched++
            }
        }
    }
    return rule.evaluate(spec.childFields, values, matched)
}

internal fun AppStore.previewLinkedRule(
    app: SavedApp, parentId: Long, childId: Long?, before: LinkedRow?, input: Record,
): RuleResult = forDesign(app.design(), false) {
    val spec = linkedWindow(app, parentId, childId)
    val scope = LinkedScope(app.id, childId ?: parentId, childId != null)
    if (before != null) checkLinkedBefore(scope, spec.childFields, before)
    val rule = requireNotNull(spec.rule) { "Choose a screen with a rule." }
    val raw = normalizeRecord(spec.childFields.filterNot { it.name == rule.output }, input)
    val result = ruleResult(scope, spec, before, raw)
    linkedAmount(spec, raw + (rule.output to result.proposed))
    result
}

internal fun AppStore.applyAutomation(review: AutomationReview): SavedApp =
    writeLinked(review.app, review.parentId, null, review.before, review.input, review)

private fun SQLiteDatabase.checkedLinkedInput(
    spec: LinkedSpec, scope: LinkedScope, before: LinkedRow?, input: Record,
): Record {
    val fields = if (scope.parentId == null) spec.parentFields else spec.childFields
    val values = normalizeRecord(fields, input)
    if (before != null) checkLinkedBefore(scope, fields, before)
    if (scope.parentId != null && spec.rule != null) {
        val expected = ruleResult(scope, spec, before, values)
        require(values[spec.rule.output] == expected.proposed) { "The proposed value changed. Review the record again." }
    }
    return values
}

internal fun SQLiteDatabase.checkAutomationSource(
    app: SavedApp, parentId: Long, before: LinkedRow?, input: Record,
): Record {
    val spec = linkedWindow(app, parentId, null)
    require(spec.automation != null) { "Choose an app with an automation." }
    val values = checkedLinkedInput(spec, LinkedScope(app.id, parentId), before, input)
    linkedAmount(spec, values)
    if (before == null) require(linkedCounts(app.id, true).children < MAX_LINKED_CHILDREN) { "The child list is full." }
    return values
}

private fun AppStore.writeLinked(
    app: SavedApp, parentId: Long?, childId: Long?, before: LinkedRow?, input: Record, review: AutomationReview? = null,
): SavedApp =
    forDesign(app.design(), true) {
        val spec = linkedWindow(app, parentId, childId)
        val scope = LinkedScope(app.id, childId ?: parentId, childId != null)
        val values = checkedLinkedInput(spec, scope, before, input)
        val amount = if (parentId == null) null else linkedAmount(spec, values)
        // Re-read permission in this transaction even if the preview showed the automation as off.
        val automatic = if (parentId != null && childId == null && spec.automation != null) {
            val access = currentAutomationAccess(app)
            require(review != null || !access.allowed) { "Review the automation before saving." }
            val result = automationOutcome(app, before, values, access)
            review?.verify(this@writeLinked, app, parentId, before, values, access, result)
            result.detail
        } else {
            require(review == null) { "Review the record again." }
            null
        }
        val sourceId = if (before == null) {
            val count = linkedCounts(app.id)
            when {
                scope.detail -> require(count.details < MAX_LINKED_DETAILS) { "The detail list is full." }
                parentId == null -> require(count.parents < MAX_LINKED_PARENTS) { "The parent list is full." }
                else -> require(count.children < MAX_LINKED_CHILDREN) { "The child list is full." }
            }
            insertLinkedRow(app.id, scope.parentId, values, amount, scope.detail)
        } else {
            if (values != before.values) {
                if (scope.detail) requireNoInvoicePayments(app.id, before.id)
                check(update(scope.table, ContentValues().apply {
                    put("payload", encodeRecords(listOf(values)))
                    put("amount", amount)
                }, "${scope.where} AND id=?", scope.args + before.id.toString()) == 1)
            }
            before.id
        }
        if (automatic != null) {
            val detailId = insertLinkedRow(app.id, sourceId, automatic,
                linkedAmount(spec.detailSpec(), automatic), detail = true)
            recordAutomation(app, sourceId, detailId)
        }
        val db = this
        with(this@writeLinked) { db.current(app.id, app.revision) }
    }

internal fun AppStore.removeLinked(app: SavedApp, parentId: Long?, before: LinkedRow): SavedApp =
    deleteLinked(app, parentId, null, before)

internal fun AppStore.removeLinkedDetail(
    app: SavedApp, parentId: Long, childId: Long, before: LinkedRow,
): SavedApp = deleteLinked(app, parentId, childId, before)

private fun AppStore.deleteLinked(app: SavedApp, parentId: Long?, childId: Long?, before: LinkedRow): SavedApp =
    forDesign(app.design(), true) {
        val spec = linkedWindow(app, parentId, childId)
        val fields = if (parentId == null) spec.parentFields else spec.childFields
        val scope = LinkedScope(app.id, childId ?: parentId, childId != null)
        checkLinkedBefore(scope, fields, before)
        if (scope.detail) requireNoInvoicePayments(app.id, before.id)
        if (parentId == null && spec.reference != null) requireNoLinkedReferences(app.id, before.id)
        if (parentId == null || spec.details != null) {
            require(linkedCount(LinkedScope(app.id, before.id, parentId != null)) == 0) { LINKED_NOT_EMPTY }
        }
        val screen = when {
            childId != null -> 2
            parentId != null -> 1
            else -> 0
        }
        requireNoRelatedChildren(app.id, RelatedOwner(screen, before.id))
        check(delete(scope.table, "${scope.where} AND id=?", scope.args + before.id.toString()) == 1)
        val db = this
        with(this@deleteLinked) { db.current(app.id, app.revision) }
    }

/** Resolve the complete path on every read and write, even for a known leaf ID. */
private fun SQLiteDatabase.linkedWindow(app: SavedApp, parentId: Long?, childId: Long?): LinkedSpec {
    val spec = requireNotNull(app.definition.linked) { "Select a linked records app." }
    require(recordVersion(app.id) == app.recordVersion) { LINKED_CHANGED }
    if (parentId != null) checkLinkedParent(app.id, parentId)
    if (childId == null) return spec
    require(parentId != null && childId > 0 && rawQuery(
        "SELECT 1 FROM linked_rows WHERE app_id=? AND parent_id=? AND id=?",
        arrayOf(app.id.toString(), parentId.toString(), childId.toString()),
    ).use { it.moveToFirst() }) { "Choose a child from this parent." }
    return spec.detailSpec()
}

private fun SQLiteDatabase.checkLinkedParent(appId: Long, parentId: Long) {
    require(parentId > 0 && rawQuery(
        "SELECT 1 FROM linked_rows WHERE app_id=? AND id=? AND parent_id IS NULL",
        arrayOf(appId.toString(), parentId.toString()),
    ).use { it.moveToFirst() }) { "Select a parent from this app." }
}

private fun SQLiteDatabase.checkLinkedBefore(scope: LinkedScope, fields: List<RecordField>, before: LinkedRow) {
    require(before.id > 0 && rawQuery(
        "SELECT payload FROM ${scope.table} WHERE ${scope.where} AND id=?", scope.args + before.id.toString(),
    ).use { it.moveToFirst() && decodeLinked(fields, it.getString(0)) == before.values }) { LINKED_CHANGED }
}

private fun SQLiteDatabase.linkedCount(scope: LinkedScope): Int = rawQuery(
    "SELECT count(*) FROM ${scope.table} WHERE ${scope.where}", scope.args,
).use { rows ->
    check(rows.moveToFirst())
    val limit = if (scope.detail) MAX_LINKED_DETAILS else MAX_LINKED_CHILDREN
    rows.getInt(0).also { check(it in 0..limit) }
}

private fun SQLiteDatabase.insertLinkedRow(
    appId: Long, parentId: Long?, row: Record, amount: String?, detail: Boolean = false,
): Long =
    insertOrThrow(if (detail) "linked_details" else "linked_rows", null, ContentValues().apply {
        put("app_id", appId)
        put("parent_id", parentId)
        put("payload", encodeRecords(listOf(row)))
        put("amount", amount)
    })

internal fun decodeLinked(fields: List<RecordField>, payload: String): Record =
    decodeRecords(payload).single().also { check(normalizeRecord(fields, it) == it) }

internal fun linkedAmount(spec: LinkedSpec, row: Record): String? {
    val amount = spec.value(row)
    check((spec.formula == null) == (amount == null))
    if (amount != null) linkedDecimal(amount)
    return amount
}

private fun linkedDecimal(amount: String): BigDecimal =
    amount.toBigDecimal().also { check(it.scale() == 2 && it.toPlainString() == amount) }

/** The caller keeps the archive capture in the same snapshot as its app definition. */
internal fun SQLiteDatabase.captureLinked(id: Long, spec: LinkedSpec): List<LinkedGroup> {
    checkLinkedArchiveTarget(id, spec)
    val counts = linkedCounts(id, spec.details != null)
    val parents = rawQuery(
        "SELECT id,payload FROM linked_rows WHERE app_id=? AND parent_id IS NULL ORDER BY id", arrayOf(id.toString()),
    ).use { rows ->
        buildMap { while (rows.moveToNext()) put(rows.getLong(0), decodeLinked(spec.parentFields, rows.getString(1))) }
    }
    val children = mutableMapOf<Long, MutableList<LinkedRow>>()
    rawQuery(
        "SELECT parent_id,id,payload,amount FROM linked_rows WHERE app_id=? AND parent_id IS NOT NULL ORDER BY parent_id,id",
        arrayOf(id.toString()),
    ).use { rows ->
        while (rows.moveToNext()) {
            val parent = rows.getLong(0)
            check(parent in parents)
            val child = decodeLinked(spec.childFields, rows.getString(2))
            check(linkedAmount(spec, child) == rows.getString(3))
            children.getOrPut(parent) { mutableListOf() }.add(LinkedRow(rows.getLong(1), child))
        }
    }
    check(parents.size == counts.parents && children.values.sumOf { it.size } == counts.children)
    val details = mutableMapOf<Long, MutableList<Record>>()
    val receipts = captureAutomationReceipts(id)
    val order = receipts.keys.withIndex().associate { it.value to it.index + 1 }
    val outputs = mutableMapOf<Long, Int>()
    if (spec.details != null) {
        val nested = spec.detailSpec()
        rawQuery(
            "SELECT parent_id,payload,amount,id FROM linked_details WHERE app_id=? ORDER BY parent_id,id",
            arrayOf(id.toString()),
        ).use { rows ->
            while (rows.moveToNext()) {
                val detail = decodeLinked(nested.childFields, rows.getString(1))
                check(linkedAmount(nested, detail) == rows.getString(2))
                val childId = rows.getLong(0)
                val entries = details.getOrPut(childId) { mutableListOf() }
                entries.add(detail)
                if (receipts[childId]?.detailId == rows.getLong(3)) outputs[childId] = entries.size
            }
        }
    }
    val references = if (spec.reference != null) linkedReferences(id) else emptyMap()
    val positions = if (spec.reference != null) parents.keys.withIndex().associate { it.value to it.index + 1 } else emptyMap()
    val groups = parents.map { (parentId, values) ->
        val rows = children[parentId].orEmpty()
        LinkedGroup(values, rows.map { it.values },
            if (spec.details == null) emptyList() else rows.map { details[it.id].orEmpty() },
            if (spec.reference == null) emptyList() else rows.map { row ->
                references[row.id]?.let { positions.getValue(it) } ?: 0
            }, rows.mapIndexedNotNull { index, row ->
                receipts[row.id]?.let { event ->
                    val target = if (event.present) outputs.getValue(row.id) else 0
                    ArchivedAutomation(order.getValue(row.id), event.revision, index + 1, target)
                }
            })
    }
    check(groups.sumOf { it.history.size } == receipts.size)
    check(groups.detailCount() == counts.details.toLong())
    check(groups.sumOf { group -> group.references.count { it != 0 } } == references.size)
    return groups
}

internal fun List<LinkedGroup>.detailCount() = sumOf { group -> group.details.sumOf { it.size.toLong() } }

/** Check all levels before inserting the first parent, including persisted decimal precision. */
internal fun validateLinkedGroups(spec: LinkedSpec, groups: List<LinkedGroup>) {
    val nested = spec.details?.let { spec.detailSpec() }
    val orders = mutableSetOf<Int>()
    for ((position, group) in groups.withIndex()) {
        require(normalizeRecord(spec.parentFields, group.parent) == group.parent) { BAD_ARCHIVE }
        require(group.details.size == if (nested == null) 0 else group.children.size) { BAD_ARCHIVE }
        require(group.references.size == if (spec.reference == null) 0 else group.children.size) { BAD_ARCHIVE }
        require(group.references.all { it in 0..groups.size && it != position + 1 }) { BAD_ARCHIVE }
        var previous = 0
        for (event in group.history) {
            require(nested != null && event.revision > 0 && event.order > 0 && orders.add(event.order) &&
                event.child > previous && event.child <= group.children.size &&
                event.detail in 0..group.details[event.child - 1].size) { BAD_ARCHIVE }
            previous = event.child
        }
        for (child in group.children) {
            require(normalizeRecord(spec.childFields, child) == child) { BAD_ARCHIVE }
            linkedAmount(spec, child)
        }
        if (nested != null) for (entries in group.details) for (detail in entries) {
            require(normalizeRecord(nested.childFields, detail) == detail) { BAD_ARCHIVE }
            linkedAmount(nested, detail)
        }
    }
    require(orders.all { it <= orders.size }) { BAD_ARCHIVE }
}

/** Only restore into a fresh app, inside the same transaction that creates that app. */
internal fun SQLiteDatabase.insertLinkedArchive(id: Long, spec: LinkedSpec, groups: List<LinkedGroup>) {
    checkLinkedArchiveTarget(id, spec)
    ArchiveLimits().linked(groups.size, groups.sumOf { it.children.size.toLong() }, groups.detailCount())
    validateLinkedGroups(spec, groups)
    installLinkedRows()
    val nested = spec.details?.let {
        installLinkedDetails(id)
        spec.detailSpec()
    }
    require(linkedCounts(id, nested != null) == LinkedCounts(0, 0)) { "Restore linked records into a new app." }
    if (spec.reference != null) installLinkedReferences()
    // Insert all parents first. A secondary link can point forward to a later group.
    val ids = groups.map { insertLinkedRow(id, null, it.parent, null) }
    val history = sortedMapOf<Int, AutomationReceipt>()
    for ((position, group) in groups.withIndex()) {
        val parentId = ids[position]
        val receipts = group.history.associateBy { it.child }
        for ((index, row) in group.children.withIndex()) {
            val childId = insertLinkedRow(id, parentId, row, linkedAmount(spec, row))
            if (spec.reference != null && group.references[index] != 0) {
                insertLinkedReference(id, childId, ids[group.references[index] - 1])
            }
            val receipt = receipts[index + 1]
            var generated: Long? = null
            if (nested != null) for ((offset, detail) in group.details[index].withIndex()) {
                val detailId = insertLinkedRow(id, childId, detail, linkedAmount(nested, detail), detail = true)
                if (receipt?.detail == offset + 1) generated = detailId
            }
            if (receipt != null) {
                check((generated != null) == (receipt.detail != 0))
                history[receipt.order] = AutomationReceipt(receipt.revision, childId, generated)
            }
        }
    }
    // Membership is restored only after all referenced rows exist. Permissions stay on the original device.
    for (entry in history.values) restoreAutomationReceipt(id, entry.revision, entry.childId, entry.detailId)
}

internal fun SQLiteDatabase.checkLinkedArchiveTarget(id: Long, spec: LinkedSpec) {
    check(inTransaction())
    require(rawQuery(
        """SELECT r.definition FROM revisions r JOIN apps a ON a.id=r.app_id
           WHERE r.app_id=? ORDER BY r.revision DESC LIMIT 1""", arrayOf(id.toString()),
    ).use { it.moveToFirst() && parseDefinition(it.getString(0)).linked == spec }) {
        "The linked records do not match this app."
    }
}
