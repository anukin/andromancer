package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedLayoutStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val invoiceFields = listOf(RecordField("label", ArgumentType.TEXT),
        RecordField("amount", ArgumentType.DECIMAL))
    private val base = LinkedSpec("Customers", listOf(RecordField("name", ArgumentType.TEXT)),
        "Jobs", invoiceFields + listOf(RecordField("date", ArgumentType.DATE),
            RecordField("status", ArgumentType.TEXT)), "amount", LinkedDetails("Invoices", invoiceFields, "amount"))
    private val automation = requireNotNull(base.automationRequest(
        "When Jobs.status becomes completed create Invoices with label from label and amount from amount")).automation
    private val payment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2020-01-02", "5.00")
    private val note = mapOf("label" to "Site note", "amount" to "2.00")

    private fun AppStore.seed(spec: LinkedSpec): SavedApp {
        var app = putLinked(create(linkedDefinition("Workshop", spec)), null, null, mapOf("name" to "Sample customer"))
        val customer = linkedPage(app, null, 0).rows.single().id
        app = putLinked(app, customer, null, mapOf("label" to "Sample job", "amount" to "25.00",
            "date" to "2020-01-01", "status" to "pending"))
        val job = linkedPage(app, customer, 0).rows.single().id
        app = putLinkedDetail(app, customer, job, null, mapOf("label" to "Sample invoice", "amount" to "20.00"))
        val invoice = linkedDetailPage(app, customer, job, 0).rows.single().id
        if (spec.related.isNotEmpty()) transaction(true) {
            ensureRelated(app.id, spec)
            insertRelated(app.id, spec, 3, RelatedOwner(2, invoice), note)
        }
        return applyPayment(reviewPayment(get(app.id), InvoicePath(customer, job, invoice), payment))
    }

    private fun SavedApp.spec(): LinkedSpec = requireNotNull(definition.linked)

    @Test fun layoutAndResetPreserveRowsTotalsAndPaymentsWhileRevokingPermission() {
        AppStore(context, null).use { db ->
            val saved = db.seed(base.copy(automation = automation))
            db.reviewAutomationAccess(saved, db.automationAccess(saved), true).save(db)
            val before = db.get(saved.id)
            assertTrue(db.automationAccess(before).allowed)
            val customers = db.linkedPage(before, null, 0)
            val customer = customers.rows.single().id
            val jobs = db.linkedPage(before, customer, 0)
            val job = jobs.rows.single().id
            val invoices = db.linkedDetailPage(before, customer, job, 0)
            val invoice = invoices.rows.single().id
            assertEquals("25.00", jobs.total)
            assertEquals("20.00", invoices.total)

            val edit = linkedEditRequest(before.spec(),
                "Screen order: Jobs, Customers, Invoices. On Jobs show status, date in two columns.")
            assertTrue(edit is LinkedEdit.Layout)
            val review = db.reviewLinkedEdit(before, edit)
            val competing = db.reviewLinkedEdit(before, edit)
            assertEquals(0, review.affected)
            assertEquals(before, db.get(before.id))
            val arranged = db.applyLinkedEdit(review)
            assertEquals(before.revision + 1, arranged.revision)
            assertFalse(db.automationAccess(arranged).allowed)
            assertEquals(listOf(1, 0, 2), arranged.spec().screens().map { it.screen })
            assertEquals(ScreenLayout(1, listOf(3, 2, 0, 1), 2), arranged.spec().presentation.first())
            assertEquals(listOf("status", "date", "label", "amount"), arranged.spec().displayFields(1).map { it.name })
            assertTrue(encodeDefinition(arranged.definition).contains("\"version\":15"))
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(review) }
            assertThrows(IllegalArgumentException::class.java) { db.applyLinkedEdit(competing) }
            assertEquals(customers, db.linkedPage(arranged, null, 0))
            assertEquals(jobs, db.linkedPage(arranged, customer, 0))
            assertEquals(invoices, db.linkedDetailPage(arranged, customer, job, 0))
            db.transaction(false) { assertEquals(listOf(payment), paymentRows(arranged.id).getValue(invoice)) }

            val reset = db.reviewLinkedEdit(arranged, linkedEditRequest(arranged.spec(), "Reset layout"))
            assertEquals(0, reset.affected)
            val restored = db.applyLinkedEdit(reset)
            assertEquals(arranged.revision + 1, restored.revision)
            assertEquals(before.definition, restored.definition)
            assertEquals(listOf(0, 1, 2), restored.spec().screens().map { it.screen })
            for (revision in listOf(arranged, restored)) {
                assertEquals(before.linkedCounts, revision.linkedCounts)
                assertEquals(before.recordVersion, revision.recordVersion)
            }
            assertEquals(customers, db.linkedPage(restored, null, 0))
            assertEquals(jobs, db.linkedPage(restored, customer, 0))
            assertEquals(invoices, db.linkedDetailPage(restored, customer, job, 0))
            db.transaction(false) { assertEquals(listOf(payment), paymentRows(restored.id).getValue(invoice)) }
        }
    }

    @Test fun archiveChecksEveryRevisionAndRestoresPaymentAndRelatedOwners() {
        AppStore(context, null).use { db ->
            val before = db.seed(base.copy(related = listOf(RelatedScreen("Notes", 2, invoiceFields, "amount"))))
            val edit = linkedEditRequest(before.spec(), "Screen order: Notes, Jobs, Customers, Invoices.")
            val arranged = db.applyLinkedEdit(db.reviewLinkedEdit(before, edit))
            val current = db.applyLinkedEdit(db.reviewLinkedEdit(arranged, linkedEditRequest(arranged.spec(), "Reset layout")))
            assertTrue(current.spec().presentation.isEmpty())
            val archive = db.exportArchive()
            val json = archive.toString(Charsets.UTF_8)
            val downgraded = json.replaceFirst("\"version\":14", "\"version\":13")
            assertNotEquals(json, downgraded)
            assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(downgraded.toByteArray()) }
            assertArrayEquals(archive, db.exportArchive())

            db.restoreArchive(archive)
            val copy = db.all().single { it.id != current.id }
            assertEquals(listOf(3, 2, 1), db.history(copy.id))
            // A restore into the original database assigns the copy a distinct title on every revision.
            assertEquals(before.definition.copy(title = "Workshop - copy 2"), db.version(copy.id, 1))
            assertEquals(arranged.definition.copy(title = "Workshop - copy 2"), db.version(copy.id, 2))
            assertEquals(current.definition.copy(title = "Workshop - copy 2"), copy.definition)
            assertEquals(current, db.get(current.id))
            val customer = db.linkedPage(copy, null, 0).rows.single().id
            val job = db.linkedPage(copy, customer, 0).rows.single().id
            val invoice = db.linkedDetailPage(copy, customer, job, 0).rows.single().id
            db.transaction(false) {
                val originalInvoice = linkedRowIds(current.id, 2).single()
                assertNotEquals(originalInvoice, invoice)
                assertEquals(listOf(payment), paymentRows(copy.id).getValue(invoice))
                val (owner, row) = relatedRows(copy.id, copy.spec(), 3).single()
                assertEquals(RelatedOwner(2, invoice), owner)
                assertEquals(note, row.values)
            }
        }
    }
}
