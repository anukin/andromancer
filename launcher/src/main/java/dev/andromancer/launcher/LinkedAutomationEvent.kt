package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

private const val EVENT_CHANGED = "The automation or record changed. Review the record again."

internal data class AutomationOutcome(val detail: Record?, val reason: String)

/** The write path binds an approved preview to this store, app, owner, row and device permission.
 * Input maps are copied before review, including the optional original row. */
internal class AutomationReview private constructor(
    private val issuer: AppStore,
    val app: SavedApp,
    val parentId: Long,
    val before: LinkedRow?,
    val input: Record,
    private val access: AutomationAccess,
    private val outcome: AutomationOutcome,
) {
    val detail: Record? get() = outcome.detail
    val reason: String get() = outcome.reason

    fun verify(store: AppStore, current: SavedApp, owner: Long, row: LinkedRow?, values: Record,
               permission: AutomationAccess, result: AutomationOutcome) {
        require(issuer === store && app == current && parentId == owner && before == row && values == input &&
            access == permission && outcome == result) { EVENT_CHANGED }
    }

    companion object {
        fun preview(store: AppStore, app: SavedApp, parentId: Long, before: LinkedRow?, input: Record): AutomationReview =
            store.forDesign(app.design(), false) {
                val saved = with(store) { current(app.id, app.revision) }
                require(saved == app) { EVENT_CHANGED }
                val row = before?.copy(values = immutableRecord(before.values))
                val values = immutableRecord(checkAutomationSource(saved, parentId, row, input))
                val permission = currentAutomationAccess(saved)
                AutomationReview(store, saved, parentId, row, values, permission,
                    automationOutcome(saved, row, values, permission))
            }
    }
}

private fun immutableRecord(values: Record): Record =
    java.util.Collections.unmodifiableMap(values.toMap())

internal fun AppStore.previewAutomation(app: SavedApp, parentId: Long, before: LinkedRow?, input: Record) =
    AutomationReview.preview(this, app, parentId, before, input)

internal fun SQLiteDatabase.automationOutcome(
    app: SavedApp, before: LinkedRow?, values: Record, access: AutomationAccess,
): AutomationOutcome {
    val spec = requireNotNull(app.definition.linked)
    val recipe = requireNotNull(spec.automation) { "Choose an app with an automation." }
    val detail = requireNotNull(spec.details)
    val target = detail.label
    fun skip(explanation: String) = AutomationOutcome(null, explanation)
    if (!access.allowed) return skip("Automation is off. Only the ${spec.children} record will be saved.")
    fun matches(row: Record) = recipe.condition.matches(spec.childFields, row)
    if (!matches(values)) return skip("Condition not met. No new record in $target.")
    if (before != null) {
        if (automatedBefore(app.id, before.id)) return skip("Already ran for this record. No new record in $target.")
        if (matches(before.values)) return skip("The record already matched. No new record in $target.")
        if (rawQuery("SELECT 1 FROM linked_details WHERE app_id=? AND parent_id=? LIMIT 1",
            arrayOf(app.id.toString(), before.id.toString())).use { it.moveToFirst() }) {
            return skip("This record already has entries in $target. No new record will be added.")
        }
    }
    require(linkedCounts(app.id, true).details < MAX_LINKED_DETAILS) { "No space left in $target. Review the automation." }
    val proposal = immutableRecord(recipe.destinationRecord(spec, values))
    linkedAmount(spec.detailSpec(), proposal)
    return AutomationOutcome(proposal, "Saving also adds one record to $target in this app.")
}
