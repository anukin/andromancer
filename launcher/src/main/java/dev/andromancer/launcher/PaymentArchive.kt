package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase

/** A payment refers to a one-based position in the flattened, ordered invoice tree. */
internal fun validatePaymentArchive(spec: LinkedSpec, groups: List<LinkedGroup>, payments: List<ArchivedPayment>) {
    require(payments.size <= MAX_PAYMENT_EVENTS) { BAD_ARCHIVE }
    if (payments.isEmpty()) return
    require(spec.supportsPayments) { BAD_ARCHIVE }
    val invoices = groups.flatMap { group -> group.details.flatMap { it } }
    var position = 0
    var offset = 0
    while (offset < payments.size) {
        val invoice = payments[offset].invoice
        require(invoice in 1..invoices.size && invoice > position) { BAD_ARCHIVE }
        position = invoice
        val entries = mutableListOf<PaymentEntry>()
        while (offset < payments.size && payments[offset].invoice == invoice) {
            entries.add(payments[offset++].entry)
        }
        ledgerBalance(invoices[invoice - 1], entries)
    }
}

/** Only archive positions survive capture; local SQLite identities never enter the payload. */
internal fun SQLiteDatabase.capturePayments(appId: Long, spec: LinkedSpec?, groups: List<LinkedGroup>): List<ArchivedPayment> {
    val stored = paymentRows(appId)
    if (stored.isEmpty()) return emptyList()
    val design = requireNotNull(spec) { BAD_ARCHIVE }
    require(design.supportsPayments) { BAD_ARCHIVE }
    val ids = linkedRowIds(appId, 2)
    require(ids.size == groups.detailCount().toInt() && ids.distinct().size == ids.size) { BAD_ARCHIVE }
    val positions = ids.withIndex().associate { it.value to it.index + 1 }
    require(stored.keys.all { it in positions } && stored.values.all { it.isNotEmpty() }) { BAD_ARCHIVE }
    val result = ids.flatMapIndexed { index, id -> stored[id].orEmpty().map { ArchivedPayment(index + 1, it) } }
    require(result.size <= MAX_PAYMENT_EVENTS) { BAD_ARCHIVE }
    validatePaymentArchive(design, groups, result)
    return result
}

/** Called within the transaction that allocated the restored app and its invoice rows. */
internal fun SQLiteDatabase.restorePayments(appId: Long, spec: LinkedSpec, groups: List<LinkedGroup>, payments: List<ArchivedPayment>) {
    validatePaymentArchive(spec, groups, payments)
    if (payments.isEmpty()) return
    val ids = linkedRowIds(appId, 2)
    require(ids.size == groups.detailCount().toInt()) { BAD_ARCHIVE }
    restorePaymentRows(appId, payments.map { ids[it.invoice - 1] to it.entry })
}
