package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class PaymentArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fields = listOf(RecordField("label", ArgumentType.TEXT), RecordField("amount", ArgumentType.DECIMAL))
    private fun definition(): Definition = linkedDefinition("Studio", LinkedSpec(
        "Clients", listOf(RecordField("name", ArgumentType.TEXT)), "Visits", fields, "amount",
        LinkedDetails("Invoices", fields, "amount"),
        related = listOf(RelatedScreen("Notes", 0, fields, "amount")),
    ))
    private val paid = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2020-01-02", "5.00")
    private val refund = PaymentEntry(PaymentKind.REFUND, PaymentMethod.TRANSFER, "2020-01-03", "1.00")

    private fun setup(db: AppStore): Pair<SavedApp, Long> {
        val spec = requireNotNull(definition().linked)
        var app = db.create(definition())
        app = db.putLinked(app, null, null, mapOf("name" to "Sample"))
        val parent = db.linkedPage(app, null, 0).rows.single().id
        app = db.putLinked(app, parent, null, mapOf("label" to "Visit", "amount" to "20.00"))
        val child = db.linkedPage(app, parent, 0).rows.single().id
        app = db.putLinkedDetail(app, parent, child, null, mapOf("label" to "Invoice", "amount" to "20.00"))
        val invoice = db.linkedDetailPage(app, parent, child, 0).rows.single().id
        db.transaction(true) {
            ensureRelated(app.id, spec)
            insertRelated(app.id, spec, 3, RelatedOwner(0, parent), mapOf("label" to "Note", "amount" to "2.00"))
        }
        val path = InvoicePath(parent, child, invoice)
        app = db.applyPayment(db.reviewPayment(db.get(app.id), path, paid))
        return db.applyPayment(db.reviewPayment(app, path, refund)) to invoice
    }

    @Test fun encryptedMixedArchiveRestoresPaymentsToNewInvoiceAndKeepsLegacyApp() {
        AppStore(context, null).use { db ->
            val (app, originalInvoice) = setup(db)
            db.create(localDefinition("Make a lap counter"))
            val (cipher, summary) = db.encryptedSnapshot("synthetic passphrase".toCharArray())
            assertEquals(2, summary.payments)
            assertEquals(1, summary.related)
            val review = RestoreReview.unlock(cipher, "synthetic passphrase".toCharArray())
            assertEquals(2, review.summary.payments)
            review.restore(db)
            val copy = db.all().single { it.id != app.id && it.definition.kind == "linked" }
            db.transaction(false) {
                val invoice = linkedRowIds(copy.id, 2).single()
                assertNotEquals(originalInvoice, invoice)
                assertEquals(listOf(paid, refund), paymentRows(copy.id).getValue(invoice))
                assertEquals(1, relatedRows(copy.id, requireNotNull(copy.definition.linked), 3).size)
            }
            assertEquals(2, db.all().count { it.definition.kind == "counter" })
        }
    }

    @Test fun changedTokensAreRejectedAndRestoreIsAtomic() {
        AppStore(context, null).use { db ->
            setup(db)
            val original = db.exportArchive()
            val text = original.toString(Charsets.UTF_8)
            val variants = listOf(
                text.replaceFirst("\"invoice\":1", "\"invoice\":0"),
                text.replaceFirst("\"kind\":\"PAYMENT\"", "\"kind\":\"UNKNOWN\""),
                text.replaceFirst("\"kind\":\"PAYMENT\"", "\"kind\":\"REFUND\""),
                text.replaceFirst("\"method\":\"CASH\"", "\"method\":\"UNKNOWN\""),
                text.replaceFirst("\"date\":\"2020-01-02\"", "\"date\":\"2020-02-30\""),
                text.replaceFirst("\"date\":\"2020-01-03\"", "\"date\":\"2020-01-01\""),
                text.replaceFirst("\"amount\":\"5.00\"", "\"amount\":\"5.0\""),
            )
            for (changed in variants) {
                val bad = changed.toByteArray(Charsets.UTF_8)
                assertFalse(original.contentEquals(bad))
                assertThrows(IllegalArgumentException::class.java) { inspectArchive(bad) }
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad) }
                assertArrayEquals(original, db.exportArchive())
            }
        }
    }

    @Test fun invoicesAreOrderedByTreePositionAndEachLedgerKeepsInsertionOrder() {
        AppStore(context, null).use { db ->
            var app = db.create(definition())
            app = db.putLinked(app, null, null, mapOf("name" to "First"))
            app = db.putLinked(app, null, null, mapOf("name" to "Second"))
            val parents = db.linkedPage(app, null, 0).rows
            app = db.putLinked(app, parents[1].id, null, mapOf("label" to "Second", "amount" to "20.00"))
            val child2 = db.linkedPage(app, parents[1].id, 0).rows.single().id
            app = db.putLinkedDetail(app, parents[1].id, child2, null, mapOf("label" to "Second invoice", "amount" to "20.00"))
            val invoice2 = db.linkedDetailPage(app, parents[1].id, child2, 0).rows.single().id
            app = db.putLinked(app, parents[0].id, null, mapOf("label" to "First", "amount" to "20.00"))
            val child1 = db.linkedPage(app, parents[0].id, 0).rows.single().id
            app = db.putLinkedDetail(app, parents[0].id, child1, null, mapOf("label" to "First invoice", "amount" to "20.00"))
            val invoice1 = db.linkedDetailPage(app, parents[0].id, child1, 0).rows.single().id
            val latter = InvoicePath(parents[1].id, child2, invoice2)
            val former = InvoicePath(parents[0].id, child1, invoice1)
            app = db.applyPayment(db.reviewPayment(app, latter, paid))
            app = db.applyPayment(db.reviewPayment(app, former, paid))
            app = db.applyPayment(db.reviewPayment(app, former, refund))
            val archive = decodeArchive(db.exportArchive())
            val stored = archive.apps.single()
            val events = stored.payments
            assertThrows(IllegalArgumentException::class.java) {
                encodeArchive(archive.copy(apps = listOf(stored.copy(payments = events.reversed()))))
            }
            assertEquals(listOf(1, 1, 2), events.map { it.invoice })
            assertEquals(listOf(paid, refund, paid), events.map { it.entry })
            db.restoreArchive(db.exportArchive())
            val copy = db.all().single { it.id != app.id }
            db.transaction(false) {
                val ids = linkedRowIds(copy.id, 2)
                assertEquals(listOf(paid, refund), paymentRows(copy.id).getValue(ids[0]))
                assertEquals(listOf(paid), paymentRows(copy.id).getValue(ids[1]))
            }
        }
    }

    @Test fun paymentEventsShareArchiveBudgetAndHavePerAppLimit() {
        val limits = ArchiveLimits()
        limits.linked(10000, 10000, 10000)
        limits.related(listOf(10000))
        limits.payments(10000)
        assertThrows(IllegalArgumentException::class.java) { limits.payments(1) }
        assertThrows(IllegalArgumentException::class.java) { ArchiveLimits().payments(MAX_PAYMENT_EVENTS + 1) }
    }
}
