package dev.andromancer.launcher

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import java.util.Collections

private const val PAYMENT_TABLE = "invoice_payments"
private const val PAYMENT_CAPACITY = "This app has reached its payment and refund limit."

internal fun SQLiteDatabase.hasPaymentStorage(): Boolean = rawQuery(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(PAYMENT_TABLE),
).use { it.moveToFirst() }

private fun SQLiteDatabase.installPayments() {
    check(inTransaction())
    if (hasPaymentStorage()) return
    execSQL("CREATE UNIQUE INDEX IF NOT EXISTS linked_details_app_id ON linked_details(app_id,id)")
    execSQL("""CREATE TABLE invoice_payments (
        id INTEGER PRIMARY KEY AUTOINCREMENT CHECK(id>0),
        app_id INTEGER NOT NULL REFERENCES apps(id) ON DELETE CASCADE,
        invoice_id INTEGER NOT NULL,
        kind TEXT NOT NULL CHECK(kind IN ('PAYMENT','REFUND')),
        method TEXT NOT NULL CHECK(method IN ('CASH','CARD','TRANSFER','OTHER')),
        day TEXT NOT NULL CHECK(day GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'),
        amount TEXT NOT NULL CHECK(length(amount) BETWEEN 4 AND 12 AND amount<>'0.00'
            AND substr(amount,-3,1)='.' AND substr(amount,-2) GLOB '[0-9][0-9]'
            AND substr(amount,1,length(amount)-3) NOT GLOB '*[^0-9]*'
            AND (length(amount)=4 OR substr(amount,1,1)<>'0')),
        FOREIGN KEY(app_id,invoice_id) REFERENCES linked_details(app_id,id))""")
    execSQL("CREATE INDEX invoice_payments_by_invoice ON invoice_payments(app_id,invoice_id,id)")
    execSQL("""CREATE TRIGGER invoice_payments_no_replace BEFORE INSERT ON invoice_payments
        WHEN EXISTS(SELECT 1 FROM invoice_payments WHERE id=NEW.id)
        BEGIN SELECT RAISE(ABORT,'Payment entries cannot be replaced'); END""")
    execSQL("""CREATE TRIGGER invoice_payments_no_update BEFORE UPDATE ON invoice_payments
        BEGIN SELECT RAISE(ABORT,'Payment entries cannot be edited'); END""")
    // An app cascade runs after the app row is gone. An individual event still has its app.
    execSQL("""CREATE TRIGGER invoice_payments_no_delete BEFORE DELETE ON invoice_payments
        WHEN EXISTS(SELECT 1 FROM apps WHERE id=OLD.app_id)
        BEGIN SELECT RAISE(ABORT,'Payment entries cannot be deleted'); END""")
    execSQL("""CREATE TRIGGER invoice_payments_frozen_invoice BEFORE UPDATE OF payload,amount ON linked_details
        WHEN (OLD.payload IS NOT NEW.payload OR OLD.amount IS NOT NEW.amount) AND EXISTS (
            SELECT 1 FROM invoice_payments WHERE app_id=OLD.app_id AND invoice_id=OLD.id)
        BEGIN SELECT RAISE(ABORT,'Invoices with payment activity cannot be edited'); END""")
    execSQL("""CREATE TRIGGER invoice_payments_no_replace_invoice BEFORE INSERT ON linked_details
        WHEN NEW.id>0 AND EXISTS(SELECT 1 FROM invoice_payments WHERE app_id=NEW.app_id AND invoice_id=NEW.id)
        BEGIN SELECT RAISE(ABORT,'Invoices with payment activity cannot be replaced'); END""")
    execSQL("""CREATE TRIGGER invoice_payments_record_version AFTER INSERT ON invoice_payments
        BEGIN UPDATE apps SET record_version=record_version+1 WHERE id=NEW.app_id; END""")
}

internal fun SQLiteDatabase.paymentCount(appId: Long): Int {
    if (!hasPaymentStorage()) return 0
    return rawQuery("SELECT count(*) FROM invoice_payments WHERE app_id=?", arrayOf(appId.toString())).use {
        check(it.moveToFirst())
        it.getInt(0).also { count -> check(count in 0..MAX_PAYMENT_EVENTS) }
    }
}

internal fun SQLiteDatabase.requirePaymentCapacity(appId: Long) {
    require(paymentCount(appId) < MAX_PAYMENT_EVENTS) { PAYMENT_CAPACITY }
}

internal fun SQLiteDatabase.requireNoInvoicePayments(appId: Long, invoiceId: Long) {
    if (!hasPaymentStorage()) return
    require(!rawQuery("SELECT 1 FROM invoice_payments WHERE app_id=? AND invoice_id=? LIMIT 1",
        arrayOf(appId.toString(), invoiceId.toString())).use { it.moveToFirst() }) {
        "An invoice with payment or refund activity cannot be edited or deleted."
    }
}

/** The archive checks each complete ledger first. Resolve all local owners in one scan. */
internal fun SQLiteDatabase.restorePaymentRows(appId: Long, entries: List<Pair<Long, PaymentEntry>>) {
    check(inTransaction())
    if (entries.isEmpty()) return
    require(entries.size <= MAX_PAYMENT_EVENTS) { PAYMENT_CAPACITY }
    require(recordVersion(appId) in 0L..(Long.MAX_VALUE - entries.size)) { "This app has reached its record version limit." }
    require(paymentCount(appId) == 0) { "Restore into an empty ledger." }
    val spec = paymentDesign(appId)
    val byInvoice = entries.groupBy({ it.first }, { it.second }).toMutableMap()
    rawQuery("SELECT id,payload FROM linked_details WHERE app_id=? LIMIT ?", arrayOf(appId.toString(),
        (MAX_LINKED_DETAILS + 1).toString())).use { rows ->
        check(rows.count <= MAX_LINKED_DETAILS)
        while (rows.moveToNext()) {
            val events = byInvoice.remove(rows.getLong(0)) ?: continue
            ledgerBalance(decodeLinked(requireNotNull(spec.details).fields, rows.getString(1)), events)
        }
    }
    require(byInvoice.isEmpty()) { "The restored payment entries do not match this app's invoices." }
    installPayments()
    paymentInsert().use { insert -> entries.forEach { (invoice, entry) -> insert.addPayment(appId, invoice, entry) } }
}

private fun SQLiteDatabase.paymentDesign(appId: Long): LinkedSpec {
    val supported = rawQuery("SELECT definition FROM revisions WHERE app_id=? ORDER BY revision DESC LIMIT 1",
        arrayOf(appId.toString())).use { cursor ->
        if (cursor.moveToFirst()) parseDefinition(cursor.getString(0)).linked else null
    }
    return requireNotNull(supported?.takeIf { it.supportsPayments }) { "Choose an app with a supported invoice list." }
}

internal fun SQLiteDatabase.appendPayment(appId: Long, invoiceId: Long, entry: PaymentEntry) {
    check(inTransaction())
    requirePaymentCapacity(appId)
    require(recordVersion(appId) in 0L until Long.MAX_VALUE) { "This app has reached its record version limit." }
    installPayments()
    paymentInsert().use { it.addPayment(appId, invoiceId, entry) }
}

private fun SQLiteDatabase.paymentInsert() = compileStatement(
    "INSERT INTO invoice_payments(app_id,invoice_id,kind,method,day,amount) VALUES(?,?,?,?,?,?)",
)

private fun SQLiteStatement.addPayment(appId: Long, invoiceId: Long, entry: PaymentEntry) {
    bindLong(1, appId)
    bindLong(2, invoiceId)
    bindString(3, entry.kind.name)
    bindString(4, entry.method.name)
    bindString(5, entry.date)
    bindString(6, entry.amount)
    check(executeInsert() > 0)
}

/** Group in insertion order rather than by the day recorded on an event. */
internal fun SQLiteDatabase.paymentRows(appId: Long): Map<Long, List<PaymentEntry>> = readPaymentRows(appId, null)

internal fun SQLiteDatabase.readPaymentRows(appId: Long, invoiceId: Long?): Map<Long, List<PaymentEntry>> {
    if (!hasPaymentStorage()) return emptyMap()
    val where = if (invoiceId == null) "payment.app_id=?" else "payment.app_id=? AND payment.invoice_id=?"
    val args = if (invoiceId == null) arrayOf(appId.toString()) else arrayOf(appId.toString(), invoiceId.toString())
    val groups = linkedMapOf<Long, MutableList<PaymentEntry>>()
    rawQuery("""SELECT payment.invoice_id,payment.kind,payment.method,payment.day,payment.amount,detail.id
        FROM invoice_payments payment LEFT JOIN linked_details detail ON detail.app_id=payment.app_id AND detail.id=payment.invoice_id
        WHERE $where ORDER BY payment.invoice_id,payment.id LIMIT ?""", args + (MAX_PAYMENT_EVENTS + 1).toString()).use { rows ->
        var seen = 0
        while (rows.moveToNext()) {
            check(++seen <= MAX_PAYMENT_EVENTS && !rows.isNull(5))
            val event = PaymentEntry(PaymentKind.valueOf(rows.getString(1)), PaymentMethod.valueOf(rows.getString(2)),
                rows.getString(3), rows.getString(4))
            check(event == event.normalized())
            groups.getOrPut(rows.getLong(0)) { mutableListOf() }.add(event)
        }
    }
    return groups.mapValues { (_, entries) -> Collections.unmodifiableList(entries) }
}
