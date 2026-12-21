package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.util.Collections

private const val PAYMENT_CHANGED = "The app or its invoice history changed. Review the entry again."
private const val INVOICE_PATH = "Choose an invoice under this visit and owner."

/** Copies do not receive the issuing store, even if their other properties still match. */
internal data class PaymentReview(
    val app: SavedApp,
    val ledger: InvoiceLedger,
    val entry: PaymentEntry,
    val after: LedgerBalance,
) {
    private var issuer: AppStore? = null

    internal fun checkIssuer(store: AppStore) = require(issuer === store) { PAYMENT_CHANGED }

    companion object {
        internal fun read(store: AppStore, app: SavedApp, path: InvoicePath, entry: PaymentEntry): PaymentReview =
            store.forDesign(app.design(), false) {
                checkedPaymentReview(app, path, entry).also { it.issuer = store }
            }
    }
}

internal fun AppStore.invoiceLedger(app: SavedApp, path: InvoicePath): InvoiceLedger =
    forDesign(app.design(), false) { readInvoiceLedger(app, path) }

internal fun AppStore.invoiceLedgers(app: SavedApp): List<InvoiceLedger> =
    forDesign(app.design(), false) { readInvoiceLedgers(app, null) }

internal fun AppStore.reviewPayment(app: SavedApp, path: InvoicePath, entry: PaymentEntry): PaymentReview =
    PaymentReview.read(this, app, path, entry)

internal fun AppStore.applyPayment(review: PaymentReview): SavedApp {
    review.checkIssuer(this)
    val app = review.app
    return forDesign(app.design(), true) {
        val current = checkedPaymentReview(app, review.ledger.path, review.entry)
        require(current == review) { PAYMENT_CHANGED }
        appendPayment(app.id, review.ledger.path.invoice, review.entry)
        val db = this
        with(this@applyPayment) { db.current(app.id, app.revision) }.also { updated ->
            check(updated.recordVersion == app.recordVersion + 1)
        }
    }
}

private fun SQLiteDatabase.checkedPaymentReview(app: SavedApp, path: InvoicePath, entry: PaymentEntry): PaymentReview {
    val normalized = entry.normalized()
    require(!LocalDate.parse(normalized.date).isAfter(LocalDate.now())) { "Use today or an earlier date." }
    val ledger = readInvoiceLedger(app, path)
    requirePaymentCapacity(app.id)
    val after = ledgerBalance(ledger.invoice.values, ledger.entries + normalized)
    return PaymentReview(app, ledger, normalized, after)
}

private fun SQLiteDatabase.readInvoiceLedger(app: SavedApp, path: InvoicePath): InvoiceLedger {
    require(path.owner > 0 && path.child > 0 && path.invoice > 0) { INVOICE_PATH }
    return requireNotNull(readInvoiceLedgers(app, path).singleOrNull()) { INVOICE_PATH }
}

/** One ordered invoice scan and one ordered event scan. The joins confirm both ancestors. */
private fun SQLiteDatabase.readInvoiceLedgers(app: SavedApp, path: InvoicePath?): List<InvoiceLedger> {
    val spec = requireNotNull(app.definition.linked) { "Choose an app with a supported invoice list." }
    require(spec.supportsPayments) { "Choose an app with a supported invoice list." }
    require(recordVersion(app.id) == app.recordVersion) { PAYMENT_CHANGED }
    val invoiceFields = requireNotNull(spec.details).fields
    val events = readPaymentRows(app.id, path?.invoice)
    val where = if (path == null) "invoice.app_id=?" else "invoice.app_id=? AND owner.id=? AND child.id=? AND invoice.id=?"
    val args = if (path == null) arrayOf(app.id.toString())
        else arrayOf(app.id.toString(), path.owner.toString(), path.child.toString(), path.invoice.toString())
    val owners = mutableMapOf<Long, LinkedRow>()
    val children = mutableMapOf<Long, LinkedRow>()
    val ledgers = rawQuery("""SELECT owner.id,owner.payload,child.id,child.payload,invoice.id,invoice.payload,invoice.amount
        FROM linked_details invoice JOIN linked_rows child ON child.app_id=invoice.app_id AND child.id=invoice.parent_id
        JOIN linked_rows owner ON owner.app_id=child.app_id AND owner.id=child.parent_id AND owner.parent_id IS NULL
        WHERE $where ORDER BY invoice.id LIMIT ?""", args + (MAX_LINKED_DETAILS + 1).toString()).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                check(size < MAX_LINKED_DETAILS)
                val owner = owners.getOrPut(rows.getLong(0)) { ledgerRow(rows.getLong(0), spec.parentFields, rows.getString(1)) }
                val child = children.getOrPut(rows.getLong(2)) { ledgerRow(rows.getLong(2), spec.childFields, rows.getString(3)) }
                val invoice = ledgerRow(rows.getLong(4), invoiceFields, rows.getString(5))
                check(rows.getString(6) == invoice.values["amount"])
                add(InvoiceLedger(owner, child, invoice, events[invoice.id].orEmpty()))
            }
        }
    }
    if (path == null) check(ledgers.sumOf { it.entries.size } == events.values.sumOf { it.size })
    return ledgers
}

private fun ledgerRow(id: Long, fields: List<RecordField>, payload: String): LinkedRow =
    LinkedRow(id, Collections.unmodifiableMap(decodeLinked(fields, payload)))
