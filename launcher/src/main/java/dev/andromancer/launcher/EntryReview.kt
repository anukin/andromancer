package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.util.concurrent.atomic.AtomicBoolean

internal data class EntryPlan(
    val source: SavedDesign, val request: EntryRequest, val stock: SavedDesign? = null,
    // A prior stock answer binds this sale to the exact inventory snapshot that was checked.
    val order: StockOrder? = null,
) {
    init { order?.validate(stock, request) }
}

internal data class EntryChange(
    val source: SavedDesign,
    val version: Long,
    val rowId: Long?,
    val position: Int?,
    val before: Record?,
    val after: Record,
    val soldUnits: String? = null,
) {
    fun call(): AppCall {
        if (before == null) return AppCall(source.id, source.revision, "insert", after)
        val target = before.mapKeys { "old." + it.key } + ("position" to requireNotNull(position).toString())
        if (soldUnits != null) return AppCall(source.id, source.revision, "sell", target + ("units" to soldUnits))
        return AppCall(source.id, source.revision, "update", target + after)
    }
}

internal class EntryDraft(val plan: EntryPlan, val changes: List<EntryChange>) {
    private val used = AtomicBoolean()
    fun consume() = require(used.compareAndSet(false, true)) { "Review the entry again." }
}

internal sealed interface EntryStep {
    data class Choose(val options: List<EntryPlan>) : EntryStep
    data class Review(val draft: EntryDraft) : EntryStep
}

private val descriptions = setOf("item", "description", "job", "product", "service", "work", "task")

private fun Definition.invoiceInputs(): InvoiceColumns? {
    if (form?.pdf == null || invoiceIssue(this) != null) return null
    return invoiceColumns(fields)
}

private fun Definition.description(): String? =
    fields.singleOrNull { it.type == ArgumentType.TEXT && it.name in descriptions }?.name

private fun Definition.invoiceDay(): String? = fields.singleOrNull { it.isInvoiceDate() }?.name

/** Match declarations only. No customer, amount or note is read while choosing an app. */
internal fun EntryRequest.supports(source: SavedDesign): Boolean {
    val design = source.definition
    if (target != null && !design.title.equals(target, true)) return false
    if (design.form == null || design.fields.isEmpty() || invoiceIssue(design) != null) return false
    return when (this) {
        is EntryRequest.Correction -> position in 1..MAX_STORED_ROWS && changes.isNotEmpty() &&
            changes.keys.all { key -> design.fields.any { it.name == key } }
        is EntryRequest.Payment -> design.invoiceInputs() != null && design.paymentField() != null &&
            design.invoiceDay() != null && status in setOf("paid", "unpaid")
        is EntryRequest.Invoice -> design.form.budgetField == null &&
            design.invoiceInputs() != null && design.invoiceDay() != null &&
            design.description() != null && design.fields.size == (if (design.paymentField() == null) 5 else 6)
    }
}

internal fun entryPlans(request: EntryRequest, designs: List<SavedDesign>): List<EntryPlan> =
    designs.filter(request::supports).map { EntryPlan(it, request) }.also {
        require(it.isNotEmpty()) {
            when (request) {
                is EntryRequest.Payment -> "Open a dated invoice form and add a payment status first."
                is EntryRequest.Invoice -> "Choose a dated invoice form with a job, quantity and price."
                is EntryRequest.Correction -> "Check the saved form name and field names."
            }
        }
    }

private fun EntryRequest.Invoice.fields(design: Definition): Record {
    val fields = requireNotNull(design.invoiceInputs())
    require(RecordField(fields.quantity, ArgumentType.DECIMAL).normalize(quantity) != "0.00") {
        "Enter a positive quantity."
    }
    return buildMap {
        put(fields.recipient, customer)
        put(fields.quantity, quantity)
        put(fields.price, price)
        put(requireNotNull(design.description()), job)
        put(requireNotNull(design.invoiceDay()), date)
        design.paymentField()?.let { put(it, "Unknown") }
    }
}

/** Customer identity follows exact PDF spelling. A shared newest date is ambiguous, even for equal lines. */
private fun SQLiteDatabase.latestInvoice(source: SavedDesign, customer: String): PageRow {
    val design = source.definition
    val columns = RecordColumns(design.fields)
    val name = columns.column(requireNotNull(design.invoiceInputs()).recipient, ArgumentType.TEXT)
    val date = columns.column(requireNotNull(design.invoiceDay()), ArgumentType.DATE)
    val sql = """SELECT $date, (SELECT COUNT(*) FROM record_rows e WHERE e.app_id = r.app_id AND e.id < r.id)
        FROM record_rows r WHERE app_id = ? AND $name = ? ORDER BY $date DESC, id DESC LIMIT 2"""
    val position = rawQuery(sql, arrayOf(source.id.toString(), customer)).use { cursor ->
        require(cursor.moveToFirst()) { "No invoice with that exact customer name. Check the spelling." }
        val day = cursor.getString(0)
        val number = cursor.getInt(1) + 1
        require(!cursor.moveToNext() || cursor.getString(0) != day) {
            "Several lines share the latest date. Choose a numbered entry in the app."
        }
        number
    }
    return entryAt(source, position)
}

internal fun SQLiteDatabase.prepareEntry(plan: EntryPlan): EntryChange {
    val source = plan.source
    val request = plan.request
    val design = source.definition
    require(request.supports(source)) { "Choose a compatible form." }
    val target = when (request) {
        is EntryRequest.Invoice -> null
        is EntryRequest.Payment -> latestInvoice(source, request.customer)
        is EntryRequest.Correction -> entryAt(source, request.position)
    }
    val values = when (request) {
        is EntryRequest.Invoice -> request.fields(design)
        is EntryRequest.Payment -> mapOf(requireNotNull(design.paymentField()) to request.status)
        is EntryRequest.Correction -> request.changes
    }
    if (target == null) require(recordCount(source.id) < MAX_STORED_ROWS) { "Entry limit reached." }
    val next = normalizeRecord(design.fields, target?.value.orEmpty() + values)
    require(next != target?.value) { "This entry already matches your request." }
    validateFormRows(requireNotNull(design.form), listOf(next), savedBudget(source.id))
    checkUnique(source, RecordColumns(design.fields), next, target?.id)
    return EntryChange(source, recordVersion(source.id), target?.id, target?.index?.plus(1), target?.value, next)
}
