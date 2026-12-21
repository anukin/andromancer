package dev.andromancer.launcher

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal

private const val REVIEW_AGAIN = "The app or its records changed. Review the change again."

internal data class LinkedRevision(
    val before: SavedApp,
    val after: Definition,
    val edit: LinkedEdit,
    val affected: Int,
    val oldTotal: String?,
    val newTotal: String?,
) {
    // Deliberately outside the data class constructor. A copy (even a different default
    // with identical totals and design) cannot authorize a write.
    private var issuer: AppStore? = null

    fun checkIssuer(store: AppStore) = require(issuer === store) { REVIEW_AGAIN }

    companion object {
        fun review(store: AppStore, app: SavedApp, edit: LinkedEdit) = store.transaction(false) {
            val current = with(store) { current(app.id, app.revision) }
            require(current == app) { REVIEW_AGAIN }
            migrateLinked(current, edit, writing = false).also { it.issuer = store }
        }
    }
}

internal fun AppStore.reviewLinkedEdit(app: SavedApp, edit: LinkedEdit): LinkedRevision =
    LinkedRevision.review(this, app, edit)

internal fun AppStore.applyLinkedEdit(review: LinkedRevision): SavedApp = transaction(true) {
    review.checkIssuer(this@applyLinkedEdit)
    val app = current(review.before.id, review.before.revision)
    require(app == review.before) { REVIEW_AGAIN }
    val verified = migrateLinked(app, review.edit, writing = true)
    require(verified == review) { REVIEW_AGAIN }
    appendRevision(app.id, app.revision + 1, verified.after, app.data).also {
        check(it.recordVersion == app.recordVersion + verified.affected && it.linkedCounts == app.linkedCounts)
    }
}

private fun LinkedEdit.transform(row: Record, prior: String?): Record = when (this) {
    is LinkedEdit.Layout -> error("Layout changes never rewrite records.")
    is LinkedEdit.Add -> row + (field.name to initial)
    is LinkedEdit.Rename -> row.mapKeys { if (it.key == from) to else it.key }
    is LinkedEdit.Formula -> row
    is LinkedEdit.Attach, is LinkedEdit.Related -> error("A new screen has no existing rows.")
    is LinkedEdit.Rule -> error("A rule changes future proposals only.")
    is LinkedEdit.Offer -> {
        val previous = requireNotNull(prior)
        require(previous.toBigDecimal().signum() >= 0 && previous.toBigDecimal() < 1_000_000_000.toBigDecimal()) {
            "A previous total cannot be saved as a price. Check for negative or oversized amounts."
        }
        row + ("net" to previous)
    }
    is LinkedEdit.Reference, is LinkedEdit.Rollup -> error("Connections never rewrite rows.")
    is LinkedEdit.Chart, is LinkedEdit.MoveChart -> error("Dashboard changes never rewrite rows.")
    is LinkedEdit.Automation -> error("Designing an automation does not run it.")
}

/** Both passes use the same validation and per-row rounding. The write pass runs inside
 * the revision transaction. Close each cursor before updating the rows it returned. */
private fun SQLiteDatabase.migrateLinked(app: SavedApp, requested: LinkedEdit, writing: Boolean): LinkedRevision {
    require(app.revision < Int.MAX_VALUE) { "This app has reached its revision limit." }
    val design = app.definition.editedLinkedDesign(requested)
    val original = requireNotNull(app.definition.linked)
    val updated = requireNotNull(design.linked)
    require(original.details == updated.details || paymentCount(app.id) == 0) {
        "The invoice screen cannot change while it has payment or refund activity."
    }
    // The same size limit applies to a review, the saved revision and a later restore.
    encodeDefinition(design)
    if (requested is LinkedEdit.Layout) {
        return LinkedRevision(app, design, LinkedEdit.Layout(updated.presentation), 0, null, null)
    }
    if (requested is LinkedEdit.Automation) {
        return LinkedRevision(app, design, LinkedEdit.Automation(updated.automation), 0, null, null)
    }
    if (requested is LinkedEdit.Chart || requested is LinkedEdit.MoveChart) {
        val edit = if (requested is LinkedEdit.Chart && requested.chart != null)
            requested.copy(chart = updated.charts[requested.index]) else requested
        return LinkedRevision(app, design, edit, 0, null, null)
    }
    if (requested is LinkedEdit.Reference || requested is LinkedEdit.Rollup) {
        // Never silently relabel existing links as a different role or strand a target.
        if (requested is LinkedEdit.Reference && original.reference != null) requireNoLinkedReferences(app.id)
        return LinkedRevision(app, design, requested, 0, null, null)
    }
    if (requested is LinkedEdit.Rule) {
        return LinkedRevision(app, design, requested.copy(rule = updated.ruleAt(requested.level)), 0, null, null)
    }
    if (requested is LinkedEdit.Related) {
        val screen = updated.related.last()
        return LinkedRevision(app, design, LinkedEdit.Related(screen), 0, null, screen.formula?.let { "0.00" })
    }
    if (requested is LinkedEdit.Attach) {
        val detail = requireNotNull(updated.details)
        val fields = java.util.Collections.unmodifiableList(detail.fields.toList())
        val snapshot = LinkedEdit.Attach(detail.copy(fields = fields))
        return LinkedRevision(app, design, snapshot, 0, null, detail.formula?.let { "0.00" })
    }
    // For a detail migration the child of this two-screen window is a third-screen row.
    val detailEdit = requested.target == LinkedLevel.DETAILS
    val table = if (detailEdit) "linked_details" else "linked_rows"
    val before = if (detailEdit) original.detailSpec() else original
    val after = if (detailEdit) updated.detailSpec() else updated
    val target = if (detailEdit) LinkedLevel.CHILDREN else requested.target
    val edit = if (requested is LinkedEdit.Add) requested.copy(initial = requested.field.normalize(requested.initial))
        else requested
    val all = requireNotNull(app.linkedCounts)
    val counts = if (detailEdit) LinkedCounts(0, all.details) else all
    val affected = if (target == LinkedLevel.PARENTS) counts.parents else counts.children
    require(app.recordVersion in 0..(Long.MAX_VALUE - affected)) { "This app has reached its record version limit." }
    var oldTotal = before.formula?.let { BigDecimal("0.00") }
    var newTotal = after.formula?.let { BigDecimal("0.00") }
    var lastId = 0L
    var parents = 0
    var children = 0
    while (parents + children < counts.parents + counts.children) {
        val changes = mutableListOf<Pair<Long, ContentValues>>()
        rawQuery(
            """SELECT id,parent_id,payload,amount FROM $table
               WHERE app_id=? AND id>? ORDER BY id LIMIT 100""",
            arrayOf(app.id.toString(), lastId.toString()),
        ).use { rows ->
            check(rows.count > 0)
            while (rows.moveToNext()) {
                lastId = rows.getLong(0)
                val child = !rows.isNull(1)
                val level = if (child) LinkedLevel.CHILDREN else LinkedLevel.PARENTS
                if (child) check(++children <= counts.children) else check(++parents <= counts.parents)
                val row = decodeLinked(before.fieldsAt(level), rows.getString(2))
                val oldAmount = if (child) linkedAmount(before, row) else null
                val next = if (level == target) normalizeRecord(after.fieldsAt(level), edit.transform(row, oldAmount)) else row
                val storedAmount = if (rows.isNull(3)) null else rows.getString(3)
                check(oldAmount == storedAmount)
                val amount = if (child) linkedAmount(after, next) else null
                if (edit is LinkedEdit.Offer) check(oldAmount == amount)
                if (oldAmount != null) oldTotal = oldTotal?.add(oldAmount.toBigDecimal())
                if (amount != null) newTotal = newTotal?.add(amount.toBigDecimal())
                if (writing && level == target) {
                    changes += lastId to ContentValues().apply {
                        if (edit !is LinkedEdit.Formula) put("payload", encodeRecords(listOf(next)))
                        if (child) put("amount", amount)
                    }
                }
            }
        }
        for ((id, values) in changes) {
            check(update(table, values, "app_id=? AND id=?", arrayOf(app.id.toString(), id.toString())) == 1)
        }
    }
    return LinkedRevision(app, design, edit, affected, oldTotal?.toPlainString(), newTotal?.toPlainString())
}
