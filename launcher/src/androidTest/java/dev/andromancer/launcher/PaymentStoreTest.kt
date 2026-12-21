package dev.andromancer.launcher

import android.database.sqlite.SQLiteConstraintException
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PaymentStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)),
        "Visits", listOf(RecordField("service", ArgumentType.TEXT)), details = LinkedDetails("Invoices", listOf(
            RecordField("label", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
            RecordField("amount", ArgumentType.DECIMAL)), "amount"))
    private val firstPayment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CARD, "2024-01-02", "25.00")
    private val refund = PaymentEntry(PaymentKind.REFUND, PaymentMethod.CARD, "2024-01-03", "10.00")

    private data class Fixture(val app: SavedApp, val first: InvoicePath, val second: InvoicePath)

    private fun AppStore.fixture(name: String = "Ledger example"): Fixture {
        var app = create(linkedDefinition(name, spec))
        val paths = listOf("100.00", "50.00").map { amount ->
            app = putLinked(app, null, null, mapOf("name" to "Aster"))
            val owner = linkedPage(app, null, 0).rows.last().id
            app = putLinked(app, owner, null, mapOf("service" to "Visit"))
            val child = linkedPage(app, owner, 0).rows.single().id
            app = putLinkedDetail(app, owner, child, null,
                mapOf("label" to "Invoice", "date" to "2024-01-01", "amount" to amount))
            val invoice = linkedDetailPage(app, owner, child, 0).rows.single().id
            InvoicePath(owner, child, invoice)
        }
        return Fixture(app, paths[0], paths[1])
    }

    @Test fun reviewedPaymentsAndRefundsKeepExactBalancesAndImmutableHistory() {
        AppStore(context, null).use { db ->
            val (start, first, second) = db.fixture()
            assertFalse(db.readableDatabase.hasPaymentStorage())
            assertTrue(db.readableDatabase.paymentRows(start.id).isEmpty())
            val initial = db.invoiceLedger(start, first)
            assertEquals(LedgerBalance("100.00", "0.00", "0.00", "0.00", "100.00"), initial.balance)
            val payment = db.reviewPayment(start, first, firstPayment.copy(amount = "25"))
            assertEquals(firstPayment, payment.entry)
            assertEquals(LedgerBalance("100.00", "25.00", "0.00", "25.00", "75.00"), payment.after)
            assertFalse(db.readableDatabase.hasPaymentStorage())
            var app = db.applyPayment(payment)
            assertEquals(start.recordVersion + 1, app.recordVersion)
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewPayment(app, first, firstPayment.copy(date = LocalDate.now().plusDays(1).toString()))
            }
            assertThrows(IllegalArgumentException::class.java) { db.reviewPayment(app, first, refund.copy(amount = "25.01")) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewPayment(app, first, firstPayment.copy(amount = "75.01")) }
            assertThrows(IllegalArgumentException::class.java) { db.reviewPayment(app, first, refund.copy(date = "2024-01-01")) }
            val returned = db.reviewPayment(app, first, refund)
            assertEquals(LedgerBalance("100.00", "25.00", "10.00", "15.00", "85.00"), returned.after)
            app = db.applyPayment(returned)
            val stored = db.invoiceLedger(app, first)
            assertEquals(listOf(firstPayment, refund), stored.entries)
            assertEquals(returned.after, stored.balance)
            assertEquals(listOf(first, second), db.invoiceLedgers(app).map { it.path })
            assertTrue(db.invoiceLedger(app, second).entries.isEmpty())
            assertTrue(initial.entries.isEmpty())
            assertEquals(2, app.linkedCounts?.payments)
            assertThrows(UnsupportedOperationException::class.java) { (stored.entries as MutableList<PaymentEntry>).clear() }
        }
    }

    @Test fun completePathsAndExactStoreSnapshotsGuardEveryReview() {
        AppStore(context, null).use { db ->
            val (app, first, second) = db.fixture()
            val (other, otherFirst, _) = db.fixture("Other ledger")
            for (wrong in listOf(first.copy(owner = second.owner), first.copy(child = second.child),
                first.copy(invoice = second.invoice), otherFirst)) {
                assertThrows(IllegalArgumentException::class.java) { db.invoiceLedger(app, wrong) }
                assertThrows(IllegalArgumentException::class.java) { db.reviewPayment(app, wrong, firstPayment) }
            }
            assertThrows(IllegalArgumentException::class.java) { db.invoiceLedger(other, first) }
            val review = db.reviewPayment(app, first, firstPayment)
            assertThrows(IllegalArgumentException::class.java) { db.applyPayment(review.copy()) }
            assertThrows(IllegalArgumentException::class.java) { db.applyPayment(review.copy(entry = refund)) }
            AppStore(context, null).use { anotherStore ->
                val matching = anotherStore.fixture()
                assertEquals(app, matching.app)
                assertThrows(IllegalArgumentException::class.java) { anotherStore.applyPayment(review) }
            }
            val owner = review.ledger.owner
            val modified = db.putLinked(app, null, owner, mapOf("name" to "Aster Updated"))
            assertThrows(IllegalArgumentException::class.java) { db.applyPayment(review) }
            val fresh = db.reviewPayment(modified, first, firstPayment)
            val saved = db.applyPayment(fresh)
            assertThrows(IllegalArgumentException::class.java) { db.applyPayment(fresh) }
            assertThrows(IllegalArgumentException::class.java) { db.deleteApp(modified) }
            assertEquals(listOf(firstPayment), db.invoiceLedger(saved, first).entries)
            assertTrue(db.invoiceLedgers(other).all { it.entries.isEmpty() })
        }
    }

    @Test fun historyFreezesPaidInvoicesAndTheirSchemaButNotUnrelatedEdits() {
        AppStore(context, null).use { db ->
            val (start, first, second) = db.fixture()
            val (other, otherFirst, _) = db.fixture("Other ledger")
            var app = db.applyPayment(db.reviewPayment(start, first, firstPayment))
            val invoice = db.invoiceLedger(app, first).invoice
            for (patch in listOf("label" to "Edited", "date" to "2024-01-02", "amount" to "99.00")) {
                assertThrows(IllegalArgumentException::class.java) {
                    db.putLinkedDetail(app, first.owner, first.child, invoice, invoice.values + patch)
                }
            }
            assertThrows(IllegalArgumentException::class.java) { db.removeLinkedDetail(app, first.owner, first.child, invoice) }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(app, LinkedEdit.Formula("amount * 2", LinkedLevel.DETAILS))
            }
            assertThrows(IllegalArgumentException::class.java) {
                db.reviewLinkedEdit(app, LinkedEdit.Add(LinkedLevel.DETAILS, RecordField("note", ArgumentType.TEXT), "Unknown"))
            }
            val unpaid = db.invoiceLedger(app, second).invoice
            app = db.putLinkedDetail(app, second.owner, second.child, unpaid, unpaid.values + ("amount" to "45"))
            assertEquals("45.00", db.invoiceLedger(app, second).balance.due)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, LinkedEdit.Rename(LinkedLevel.CHILDREN, "service", "work")))
            assertEquals("Visit", db.invoiceLedger(app, first).child.values["work"])
            assertEquals(listOf(firstPayment), db.invoiceLedger(app, first).entries)

            val sql = db.writableDatabase
            assertThrows(SQLiteConstraintException::class.java) {
                sql.execSQL("DELETE FROM linked_details WHERE app_id=? AND id=?", arrayOf(app.id, first.invoice))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                sql.execSQL("""INSERT OR REPLACE INTO linked_details(id,app_id,parent_id,payload,amount)
                    VALUES(?,?,?,?,?)""", arrayOf<Any>(first.invoice, app.id, first.child,
                    encodeRecords(listOf(invoice.values + ("label" to "Replacement"))), "100.00"))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                sql.execSQL("UPDATE invoice_payments SET amount='1.00' WHERE app_id=?", arrayOf(app.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                sql.execSQL("DELETE FROM invoice_payments WHERE app_id=?", arrayOf(app.id))
            }
            assertThrows(SQLiteConstraintException::class.java) {
                sql.execSQL("""INSERT INTO invoice_payments(app_id,invoice_id,kind,method,day,amount)
                    VALUES(?,?,'PAYMENT','CASH','2024-01-02','1.00')""", arrayOf(app.id, otherFirst.invoice))
            }
            db.deleteApp(app)
            assertTrue(db.readableDatabase.paymentRows(app.id).isEmpty())
            assertEquals(other, db.get(other.id))
            assertEquals("100.00", db.invoiceLedger(other, otherFirst).balance.due)
            assertFalse(db.readableDatabase.rawQuery("PRAGMA foreign_key_check", null).use { it.moveToFirst() })
        }
    }

    @Test fun batchRestorePreservesOrderAndEnforcesTheAppWideCapacity() {
        AppStore(context, null).use { db ->
            val (start, first, second) = db.fixture()
            val cent = firstPayment.copy(amount = "0.01")
            val entries = List(MAX_PAYMENT_EVENTS) { index ->
                first.invoice to when (index) {
                    0 -> cent.copy(method = PaymentMethod.TRANSFER)
                    MAX_PAYMENT_EVENTS - 1 -> cent.copy(method = PaymentMethod.OTHER)
                    else -> cent
                }
            }
            for (bad in listOf(listOf(second.invoice to refund), listOf(first.invoice to firstPayment.copy(amount = "100.01")),
                entries + (first.invoice to cent), listOf(-1L to cent))) {
                assertThrows(IllegalArgumentException::class.java) { db.transaction(true) { restorePaymentRows(start.id, bad) } }
                assertEquals(start, db.get(start.id))
            }
            db.transaction(true) { restorePaymentRows(start.id, entries) }
            val saved = db.get(start.id)
            assertEquals(start.recordVersion + MAX_PAYMENT_EVENTS, saved.recordVersion)
            assertEquals(MAX_PAYMENT_EVENTS, saved.linkedCounts?.payments)
            assertEquals("0.00", db.invoiceLedger(saved, first).balance.due)
            assertThrows(IllegalArgumentException::class.java) { db.reviewPayment(saved, second, cent) }
            assertThrows(IllegalArgumentException::class.java) { db.transaction(true) { restorePaymentRows(saved.id, listOf(second.invoice to cent)) } }
            assertEquals(entries.map { it.second }, db.readableDatabase.paymentRows(saved.id).getValue(first.invoice))
        }
    }
}
