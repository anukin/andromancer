package dev.andromancer.launcher

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.math.BigDecimal
import org.junit.Assert.*

private const val CUSTOMER = "AsterSelected"
private const val SIBLING = "BirchSibling"
private const val SIBLING_LINE = "SiblingOnlyLine"
private const val SIBLING_DUE = "2.00"
private const val FIRST_MONDAY = "2024-03-04"
private const val SECOND_MONDAY = "2024-03-11"
private val PARTIAL = PaymentEntry(PaymentKind.PAYMENT, PaymentMethod.CASH, "2024-03-12", "5.00")
private val RETURNED = PaymentEntry(PaymentKind.REFUND, PaymentMethod.CASH, "2024-03-13", "1.25")

/** Uses the supplied design unchanged until the explicit schema review near the end. */
internal fun exerciseIndustry(context: Context, scenario: IndustryCase, design: Definition) {
    val spec = requireNotNull(design.linked)
    val label = spec.childFields.first().name
    val relatedCount = if (scenario.related.isEmpty()) 0 else 1
    val receiptCount = if (scenario.automated) 2 else 0
    AppStore(context, null).use { db ->
        var app = db.create(design)
        assertEquals(scenario.key, design, app.definition)
        assertEquals(LinkedCounts(0, 0), app.linkedCounts)
        assertFalse(db.automationAccess(app).allowed)
        assertTrue(db.invoiceLedgers(app).isEmpty())
        app = db.putLinked(app, null, null, industryFields(spec.parentFields, CUSTOMER, FIRST_MONDAY))
        app = db.putLinked(app, null, null, industryFields(spec.parentFields, SIBLING, SECOND_MONDAY))
        val (owner, other) = db.linkedPage(app, null, 0).rows.map { it.id }
        if (scenario.automated) {
            assertTrue(db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db).allowed)
            app = db.get(app.id)
        }

        val expected = listOf(scenario.firstDue, scenario.secondDue)
        val labels = listOf(scenario.firstLabel, scenario.secondLabel)
        val dates = listOf(FIRST_MONDAY, SECOND_MONDAY)
        val pricing = listOf(scenario.firstInputs, scenario.secondInputs)
        val invoicePaths = labels.indices.map { index ->
            app = db.industryEntry(app, owner, labels[index], dates[index], "completed", pricing[index],
                expected[index], scenario.discount, index + 1)
            val visit = db.linkedPage(app, owner, 0).rows.single { it.values[label] == labels[index] }
            if (!scenario.automated) {
                assertTrue(db.linkedDetailPage(app, owner, visit.id, 0).rows.isEmpty())
                app = db.industryInvoice(app, owner, visit.id, labels[index], dates[index], expected[index])
            }
            val invoice = db.linkedDetailPage(app, owner, visit.id, 0).rows.single()
            assertEquals(expected[index], invoice.values["amount"])
            assertEquals(labels[index], invoice.values["label"])
            assertEquals(dates[index], invoice.values["date"])
            InvoicePath(owner, visit.id, invoice.id)
        }
        // Keep a real sibling invoice to make the PDF negative check meaningful. The draft
        // visit must not enter the chart of completed work.
        app = db.industryEntry(app, other, SIBLING_LINE, SECOND_MONDAY, "draft", scenario.firstInputs, null, "", 0)
        val siblingVisit = db.linkedPage(app, other, 0).rows.single()
        assertTrue(db.linkedDetailPage(app, other, siblingVisit.id, 0).rows.isEmpty())
        app = db.industryInvoice(app, other, siblingVisit.id, SIBLING_LINE, SECOND_MONDAY, SIBLING_DUE)
        val siblingInvoice = db.linkedDetailPage(app, other, siblingVisit.id, 0).rows.single()
        assertEquals(SIBLING, db.invoiceLedger(app, InvoicePath(other, siblingVisit.id, siblingInvoice.id)).ownerCaption(spec))

        if (relatedCount > 0) app = db.industryRelated(app, scenario, invoicePaths)
        val chart = spec.charts.single { it.group == ChartGroup.WEEK && it.level == LinkedLevel.CHILDREN }
        db.assertIndustryChart(app, scenario, chart, owner, label)
        val second = invoicePaths.last()
        val payment = db.reviewPayment(app, second, PARTIAL)
        assertEquals(expected[1].industryMinus(PARTIAL.amount), payment.after.due)
        app = db.applyPayment(payment)
        val refund = db.reviewPayment(app, second, RETURNED)
        val outstanding = expected[1].toBigDecimal() - PARTIAL.amount.toBigDecimal() + RETURNED.amount.toBigDecimal()
        assertEquals(outstanding.toPlainString(), refund.after.due)
        app = db.applyPayment(refund)
        db.assertIndustryLedger(app, scenario)
        assertEquals(LinkedCounts(2, 3, 3, relatedCount, 2), app.linkedCounts)
        assertEquals(receiptCount, db.automationAccess(app).completed)

        db.assertIndustryPdf(app, scenario, second, spec.charts.indexOf(chart))
        val change = LinkedEdit.Add(LinkedLevel.PARENTS, RecordField("review_note", ArgumentType.TEXT), "Reviewed")
        val review = db.reviewLinkedEdit(app, change)
        assertEquals(2, review.affected)
        assertEquals(app, db.get(app.id))
        app = db.applyLinkedEdit(review)
        assertEquals(2, app.revision)
        assertTrue(db.linkedPage(app, null, 0).rows.all { it.values["review_note"] == "Reviewed" })
        db.assertIndustryChart(app, scenario, chart, owner, label)
        db.assertIndustryLedger(app, scenario)
        if (scenario.automated) {
            assertFalse(db.automationAccess(app).allowed)
            assertTrue(db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db).allowed)
        }

        val passphrase = "synthetic industry archive".toCharArray()
        val (sealed, summary) = db.encryptedSnapshot(passphrase)
        assertFalse(sealed.toString(Charsets.ISO_8859_1).contains(CUSTOMER))
        assertEquals(listOf(scenario.title), summary.titles)
        assertEquals(3, summary.linkedDetails)
        assertEquals(relatedCount, summary.related)
        assertEquals(2, summary.payments)
        AppStore(context, null).use { restored ->
            assertTrue(restored.all().isEmpty())
            val backup = RestoreReview.unlock(sealed, passphrase)
            assertEquals(summary, backup.summary)
            assertEquals(summary, backup.restore(restored))
            val copy = restored.all().single()
            assertEquals(app.definition, copy.definition)
            assertEquals(app.revision, copy.revision)
            assertEquals(design, restored.version(copy.id, 1))
            assertEquals(app.linkedCounts, copy.linkedCounts)
            val customer = restored.linkedPage(copy, null, 0).rows.single { it.values[spec.parentFields.first().name] == CUSTOMER }
            assertEquals("Reviewed", customer.values["review_note"])
            restored.assertIndustryChart(copy, scenario, chart, customer.id, label)
            restored.assertIndustryLedger(copy, scenario)
            assertEquals(AutomationAccess(0, false, receiptCount), restored.automationAccess(copy))
            val visits = restored.linkedPage(copy, customer.id, 0).rows
            val receipts = restored.automationReceipts(copy, 0)
            assertEquals(receiptCount, receipts.size)
            if (scenario.automated) assertEquals(visits.map { it.id }.toSet(), receipts.map { it.childId }.toSet())
            assertTrue(receipts.all { it.present && it.revision == 1 })
            if (relatedCount > 0) restored.assertIndustryRelated(copy, scenario, visits.map { it.id })
        }
    }
}

internal fun industryFields(fields: List<RecordField>, label: String, date: String, given: Record = emptyMap()): Record =
    fields.mapIndexed { index, field ->
        val value = given[field.name] ?: when (field.type) {
            ArgumentType.TEXT -> if (index == 0) label else "Synthetic ${field.name}"
            ArgumentType.DATE -> date
            ArgumentType.DECIMAL -> error("No synthetic amount for ${field.name}")
            ArgumentType.POSITION -> error("Unexpected position field")
        }
        field.name to value
    }.toMap()

private fun AppStore.industryEntry(
    app: SavedApp, owner: Long, label: String, date: String, status: String, pricing: Record,
    due: String?, discount: String, occurrence: Int,
): SavedApp {
    val spec = requireNotNull(app.definition.linked)
    val rule = spec.rule
    val input = industryFields(spec.childFields.filterNot { it.name == rule?.output }, label, date, pricing + ("status" to status))
    val values = if (rule == null) {
        if (due != null) assertEquals("", discount)
        normalizeRecord(spec.childFields, input)
    } else {
        val price = previewLinkedRule(app, owner, null, null, input)
        if (due != null) {
            assertEquals(discount, rule.amount)
            assertEquals(occurrence, price.matchNumber)
            assertEquals(occurrence == 2, price.applied)
            assertEquals(due, price.proposed)
        }
        normalizeRecord(spec.childFields, input + (rule.output to price.proposed))
    }
    if (due != null) assertEquals(due, spec.value(values))
    if (spec.automation == null) return putLinked(app, owner, null, values)
    val review = previewAutomation(app, owner, null, values)
    if (due == null) assertNull(review.detail)
    else assertEquals(mapOf("label" to label, "date" to date, "amount" to due), review.detail)
    return applyAutomation(review)
}

private fun AppStore.industryInvoice(app: SavedApp, owner: Long, child: Long, label: String, date: String, due: String) =
    putLinkedDetail(app, owner, child, null, mapOf("label" to label, "date" to date, "amount" to due))

private fun AppStore.assertIndustryChart(app: SavedApp, scenario: IndustryCase, chart: LinkedChart, owner: Long, label: String) {
    val summary = chartResult(app, chart)
    assertEquals(scenario.total, summary.total)
    assertEquals(2, summary.count)
    assertEquals(listOf(FIRST_MONDAY, SECOND_MONDAY), summary.buckets.map { it.key })
    assertEquals(listOf(scenario.firstDue, scenario.secondDue), summary.buckets.map { it.value })
    for ((index, bucket) in summary.buckets.withIndex()) {
        val page = chartPage(app, chart, bucket.key, 0)
        assertEquals(1, bucket.count)
        assertEquals(1, page.count)
        val record = page.rows.single()
        assertEquals(owner, record.owner?.id)
        assertEquals(if (index == 0) scenario.firstLabel else scenario.secondLabel, record.row.values[label])
    }
}

private fun AppStore.industryRelated(app: SavedApp, scenario: IndustryCase, paths: List<InvoicePath>): SavedApp {
    val spec = requireNotNull(app.definition.linked)
    val screen = spec.related.single { it.label == scenario.related }
    val index = FIRST_RELATED + spec.related.indexOf(screen)
    val owner = RelatedOwner(1, paths.first().child)
    val row = industryFields(screen.fields, if (scenario.related == "Parts") "Brake pads" else "Batch A", FIRST_MONDAY,
        if (scenario.related == "Parts") mapOf("quantity" to "2.00", "price" to "12.25") else emptyMap())
    val review = reviewRelated(app, index, owner, null, row)
    assertEquals(if (scenario.related == "Parts") "24.50" else null, review.amount)
    return applyRelated(review).also { assertIndustryRelated(it, scenario, paths.map { path -> path.child }) }
}

private fun AppStore.assertIndustryRelated(app: SavedApp, scenario: IndustryCase, childIds: List<Long>) {
    val spec = requireNotNull(app.definition.linked)
    val screen = spec.related.single { it.label == scenario.related }
    val index = FIRST_RELATED + spec.related.indexOf(screen)
    val first = relatedPage(app, index, RelatedOwner(1, childIds.first()), 0)
    val second = relatedPage(app, index, RelatedOwner(1, childIds.last()), 0)
    assertEquals(1, first.count)
    assertEquals(0, second.count)
    val expected = if (scenario.related == "Parts") "Brake pads" else "Batch A"
    val saved = first.rows.single().values
    assertEquals(expected, saved[screen.fields.first().name])
    if (scenario.related == "Parts") {
        assertEquals("2.00", saved["quantity"])
        assertEquals("12.25", saved["price"])
        assertEquals("24.50", first.total)
    } else {
        assertEquals(FIRST_MONDAY, saved["date"])
        assertNull(first.total)
    }
}

private fun String.industryMinus(amount: String) = (toBigDecimal() - amount.toBigDecimal()).toPlainString()

private fun AppStore.assertIndustryLedger(app: SavedApp, scenario: IndustryCase) {
    val ledgers = invoiceLedgers(app).associateBy { it.invoiceCaption() }
    assertEquals(setOf(scenario.firstLabel, scenario.secondLabel, SIBLING_LINE), ledgers.keys)
    val first = ledgers.getValue(scenario.firstLabel)
    val second = ledgers.getValue(scenario.secondLabel)
    val sibling = ledgers.getValue(SIBLING_LINE)
    assertEquals(scenario.firstDue, first.balance.due)
    assertTrue(first.entries.isEmpty())
    assertEquals(scenario.secondDue, second.balance.invoiced)
    assertEquals(scenario.secondDue.industryMinus("3.75"), second.balance.due)
    assertEquals(listOf(PARTIAL, RETURNED), second.entries)
    assertEquals(SIBLING_DUE, sibling.balance.due)
    assertTrue(sibling.entries.isEmpty())
    val aggregate = ledgers.values.ledgerTotals()
    assertEquals((scenario.total.toBigDecimal() + BigDecimal(SIBLING_DUE)).toPlainString(), aggregate.invoiced)
    assertEquals("3.75", aggregate.net)
}

private fun AppStore.assertIndustryPdf(app: SavedApp, scenario: IndustryCase, path: InvoicePath, chartIndex: Int) {
    val selected = businessPdfText(app, BusinessDocument.Invoice(path))
    assertScopedPdf(selected, scenario.secondLabel)
    assertTrue(selected.contains(scenario.secondDue.industryMinus("3.75")))
    val paid = businessPdfText(app, BusinessDocument.Receipt(path, 1))
    assertScopedPdf(paid, scenario.secondLabel)
    assertTrue(paid.contains("Payment receipt"))
    assertTrue(paid.contains("5.00"))
    assertTrue(paid.contains(scenario.secondDue.industryMinus("5.00")))
    val refunded = businessPdfText(app, BusinessDocument.Receipt(path, 2))
    assertScopedPdf(refunded, scenario.secondLabel)
    assertTrue(refunded.contains("Refund receipt"))
    assertTrue(refunded.contains("1.25"))
    assertTrue(refunded.contains(scenario.secondDue.industryMinus("3.75")))

    val chart = businessPdfText(app, BusinessDocument.ChartReport(chartIndex))
    assertTrue(chart.contains("Dashboard report"))
    assertTrue(chart.contains(scenario.total))
    assertTrue(chart.contains(FIRST_MONDAY) && chart.contains(SECOND_MONDAY))
    val summary = businessPdfText(app, BusinessDocument.InvoiceReport)
    assertTrue(summary.contains("Invoice report"))
    assertTrue(summary.contains((scenario.total.toBigDecimal() + BigDecimal(SIBLING_DUE) - BigDecimal("3.75")).toPlainString()))
    assertFalse(summary.contains(CUSTOMER) || summary.contains(SIBLING))
}

private fun assertScopedPdf(text: String, expected: String) {
    assertTrue("Selected customer is missing from PDF", text.contains(CUSTOMER))
    assertTrue("Selected invoice description is missing from PDF", text.contains(expected))
    assertFalse("Sibling customer leaked into PDF", text.contains(SIBLING))
    assertFalse("Sibling invoice description leaked into PDF", text.contains(SIBLING_LINE))
}

private fun AppStore.businessPdfText(app: SavedApp, request: BusinessDocument): String {
    val review = BusinessPdfReview.prepare(this, app, request)
    var output: ByteArray? = null
    review.save(this) { output = it }
    val bytes = requireNotNull(output)
    assertEquals("%PDF-", String(bytes, 0, 5, Charsets.US_ASCII))
    val descriptor = Os.memfd_create("industry-pdf-test", OsConstants.MFD_CLOEXEC)
    try {
        ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(descriptor)).use { it.write(bytes) }
        Os.lseek(descriptor, 0, OsConstants.SEEK_SET)
        return ParcelFileDescriptor.dup(descriptor).use { fd ->
            PdfRenderer(fd).use { renderer ->
                (0 until renderer.pageCount).joinToString(" ") { index ->
                    renderer.openPage(index).use { page ->
                        assertEquals(PAGE_WIDTH, page.width)
                        assertEquals(PAGE_HEIGHT, page.height)
                        page.textContents.joinToString(" ") { it.text }
                    }
                }.replace(Regex("\\s+"), " ")
            }
        }
    } finally {
        Os.close(descriptor)
    }
}
