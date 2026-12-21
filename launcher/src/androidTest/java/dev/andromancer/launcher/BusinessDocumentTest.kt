package dev.andromancer.launcher

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BusinessDocumentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val text = ArgumentType.TEXT
    private val spec = LinkedSpec("Clients", listOf(RecordField("name", text), RecordField("notes", text)), "Visits",
        listOf(RecordField("service", text), RecordField("amount", ArgumentType.DECIMAL)), "amount",
        LinkedDetails("Invoices", listOf(RecordField("label", text), RecordField("date", ArgumentType.DATE),
            RecordField("amount", ArgumentType.DECIMAL), RecordField("memo", text)), "amount"),
        charts = listOf(LinkedChart("Service totals", LinkedLevel.CHILDREN, ChartMetric.SUM, "amount",
            ChartGroup.FIELD, "service"), LinkedChart("Private groups", LinkedLevel.PARENTS, ChartMetric.COUNT,
            group = ChartGroup.FIELD, groupField = "notes")))
    private val payment = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2024-02-20", "40.00")
    private val refund = PaymentEntry(PaymentKind.REFUND, PaymentMethod.TRANSFER, "2024-02-22", "10.50")

    private fun AppStore.setup(name: String = "Willow"): SavedApp {
        var app = create(linkedDefinition(name, spec))
        for ((service, amount) in listOf("Trim" to "63", "Colour" to "108")) {
            app = putLinked(app, null, null, mapOf("name" to "Jade Example", "notes" to "Private $service"))
            val owner = linkedPage(app, null, 0).rows.last().id
            app = putLinked(app, owner, null, mapOf("service" to service, "amount" to amount))
            val visit = linkedPage(app, owner, 0).rows.single().id
            app = putLinkedDetail(app, owner, visit, null, mapOf("label" to service, "date" to "2024-02-19",
                "amount" to amount, "memo" to "Internal details"))
        }
        val path = invoiceLedgers(app).first().path
        for (event in listOf(payment, payment.copy(amount = "23.00", date = "2024-02-21"), refund))
            app = applyPayment(reviewPayment(app, path, event))
        return app
    }

    @Test fun aSingleInvoiceOrEntryNeverIncludesSiblingOrPrivateFields() {
        AppStore(context, null).use { db ->
            val app = db.setup()
            val (first, other) = db.invoiceLedgers(app).map { it.path }
            fun document(type: BusinessDocument) = BusinessPdfReview.prepare(db, app, type).content
            val invoice = document(BusinessDocument.Invoice(first))
            val initial = document(BusinessDocument.Receipt(first, 1))
            val returned = document(BusinessDocument.Receipt(first, 3))
            for (content in listOf(invoice, initial, returned)) {
                val visible = content.toString()
                for (bad in listOf("Colour", "108.00", "Private", "Internal details")) assertFalse(bad, bad in visible)
                for (good in listOf("Jade Example", "Trim", "63.00", "2024-02-19")) assertTrue(good, good in visible)
            }
            assertEquals("10.50", invoice.value)
            assertTrue(PdfLine("Net collected", "52.50") in invoice.rows)
            assertEquals("Payment receipt", initial.title)
            assertEquals("40.00", initial.value)
            assertTrue(PdfLine("Balance after entry", "23.00") in initial.rows)
            assertFalse(initial.toString().contains("10.50"))
            assertFalse(initial.toString().contains("Transfer"))
            assertEquals("Refund receipt", returned.title)
            assertEquals("10.50", returned.value)
            assertTrue(PdfLine("Method", "Transfer") in returned.rows)
            val unpaid = document(BusinessDocument.Invoice(other))
            assertEquals("108.00", unpaid.value)
            assertTrue(PdfLine("Status", "Unpaid") in unpaid.rows)
            assertFalse(unpaid.toString().contains("Trim"))
            for (bad in listOf(BusinessDocument.Receipt(first, 0), BusinessDocument.Receipt(first, 4),
                BusinessDocument.Receipt(other, 1), BusinessDocument.Invoice(first.copy(owner = other.owner)),
                BusinessDocument.Receipt(first.copy(child = other.child), 1))) {
                assertThrows(IllegalArgumentException::class.java) { document(bad) }
            }
        }
    }

    @Test fun reportsOnlyExportTheirSelectedScope() {
        AppStore(context, null).use { db ->
            val app = db.setup()
            val summary = BusinessPdfReview.prepare(db, app, BusinessDocument.InvoiceReport).content
            assertEquals("118.50", summary.value)
            assertTrue(PdfLine("Outstanding invoices", "2") in summary.rows)
            assertTrue(PdfLine("Invoiced", "171.00") in summary.rows)
            assertTrue(PdfLine("Net collected", "52.50") in summary.rows)
            for (key in listOf("Jade Example", "Trim", "Colour", "Cash", "Private", "Internal"))
                assertFalse(summary.toString().contains(key))
            val chart = BusinessPdfReview.prepare(db, app, BusinessDocument.ChartReport(0)).content
            assertEquals("171.00", chart.value)
            assertTrue(PdfLine("Trim", "63.00") in chart.rows)
            assertTrue(PdfLine("Colour", "108.00") in chart.rows)
            for (key in listOf("Jade Example", "Private", "Internal", "Cash", "52.50"))
                assertFalse(chart.toString().contains(key))
            assertThrows(IllegalArgumentException::class.java) {
                BusinessPdfReview.prepare(db, app, BusinessDocument.ChartReport(2))
            }
        }
    }

    @Test fun pickerCancellationIsSafeAndOnlyTheSameRunningAppMayUseTheResult() {
        AppStore(context, null).use { db ->
            val app = db.setup()
            fun session() = BusinessPdfPicker(BusinessPdfReview.prepare(db, app, BusinessDocument.InvoiceReport))
            val uri = Uri.parse("content://example.documents/document/synthetic")
            val picker = session()
            assertNull(picker.result(app, uri))
            assertFalse(picker.start(app.copy()))
            assertTrue(picker.start(app))
            assertFalse(picker.start(app))
            assertNull(picker.result(app, null))
            assertFalse(picker.choosing)
            assertNull(picker.result(app, uri))
            assertTrue(picker.start(app))
            assertEquals(uri, picker.result(app, uri))
            assertNull(picker.result(app, uri))
            val stale = session()
            assertTrue(stale.start(app))
            assertNull(stale.result(app.copy(), uri))
            assertThrows(IllegalArgumentException::class.java) { stale.review.save(db) { fail() } }
            val disposed = session()
            assertTrue(disposed.start(app))
            disposed.dispose()
            assertNull(disposed.result(app, uri))
            assertThrows(IllegalArgumentException::class.java) { disposed.review.save(db) { fail() } }
        }
    }

    @Test fun changedRecordsDesignAndOtherStoresCannotWriteAndSuccessCannotRepeat() {
        AppStore(context, null).use { db ->
            val app = db.setup()
            val path = db.invoiceLedgers(app).first().path
            val request = BusinessDocument.Invoice(path)
            fun review() = BusinessPdfReview.prepare(db, app, request)
            val original = review()
            val once = review()
            var writes = 0
            once.save(db) { assertEquals("%PDF-", it.take(5).toByteArray().decodeToString()); writes++ }
            assertThrows(IllegalArgumentException::class.java) { once.save(db) { writes++ } }
            AppStore(context, null).use { second ->
                val copy = second.setup()
                assertEquals(app, copy)
                assertThrows(IllegalArgumentException::class.java) { review().save(second) { writes++ } }
            }
            val next = db.applyPayment(db.reviewPayment(app, path, payment.copy(date = "2024-02-23", amount = "1")))
            assertThrows(IllegalArgumentException::class.java) { original.save(db) { writes++ } }
            assertThrows(IllegalArgumentException::class.java) { review() }
            val revised = BusinessPdfReview.prepare(db, next, request)
            db.applyLinkedEdit(db.reviewLinkedEdit(next, LinkedEdit.Rename(LinkedLevel.CHILDREN, "service", "work")))
            assertThrows(IllegalArgumentException::class.java) { revised.save(db) { writes++ } }
            assertEquals(1, writes)
        }
    }
}
