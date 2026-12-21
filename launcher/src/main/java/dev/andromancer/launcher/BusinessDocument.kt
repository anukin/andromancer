package dev.andromancer.launcher

import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

internal data class PdfLine(val label: String, val value: String)
internal data class PdfContent(
    val title: String, val business: String, val reference: String, val summary: String,
    val value: String, val rows: List<PdfLine>, val note: String,
)

internal sealed interface BusinessDocument {
    data class Invoice(val path: InvoicePath) : BusinessDocument
    /** One-based position within an immutable ledger, independent of any list sort or pagination. */
    data class Receipt(val path: InvoicePath, val number: Int) : BusinessDocument
    data object InvoiceReport : BusinessDocument
    data class ChartReport(val index: Int, val period: ChartPeriod? = null) : BusinessDocument
}

private const val STALE_PDF = "The app or its records changed. Review a fresh PDF."
private const val REOPEN_PDF = "Open the PDF preview again before saving."

private fun LedgerBalance.lines() = listOf(
    PdfLine("Invoiced", invoiced), PdfLine("Payments", paid), PdfLine("Refunds", refunded),
    PdfLine("Net collected", net), PdfLine("Balance due", due),
)

private fun InvoiceLedger.document(app: SavedApp, number: Int?): PdfContent {
    val spec = requireNotNull(app.definition.linked)
    val reference = "Invoice #${invoice.id}"
    val identity = listOfNotNull(
        PdfLine("Customer", ownerCaption(spec)),
        PdfLine("Description", invoiceCaption()),
        invoice.values["date"]?.let { PdfLine("Invoice date", it) },
    )
    if (number == null) return PdfContent("Invoice", app.definition.title, reference, "Balance due", balance.due,
        identity + PdfLine("Status", balance.status) + balance.lines(),
        "Amounts reflect the entries saved for this invoice. A recorded refund increases the balance due.")
    require(number in 1..entries.size) { "Select one recorded payment or refund." }
    val entry = entries[number - 1]
    // Keep receipts stable when later activity changes the current balance.
    val after = ledgerBalance(invoice.values, entries.take(number))
    val payment = entry.kind == PaymentKind.PAYMENT
    return PdfContent(if (payment) "Payment receipt" else "Refund receipt", app.definition.title,
        "$reference · Entry $number", if (payment) "Amount received" else "Amount refunded", entry.amount,
        identity + listOf(PdfLine("Entry date", entry.date), PdfLine("Method", entry.method.label),
            PdfLine("Invoice total", after.invoiced), PdfLine("Balance after entry", after.due)),
        "This receipt reflects the owner’s record at the time of this entry. Andromancer did not process the transaction.")
}

private fun AppStore.documentContent(app: SavedApp, request: BusinessDocument): PdfContent {
    val spec = requireNotNull(app.definition.linked) { "Open a business app." }
    val title = app.definition.title
    val content = when (request) {
        is BusinessDocument.Invoice -> invoiceLedger(app, request.path).document(app, null)
        is BusinessDocument.Receipt -> invoiceLedger(app, request.path).document(app, request.number)
        BusinessDocument.InvoiceReport -> {
            val invoices = invoiceLedgers(app)
            val total = invoices.ledgerTotals()
            PdfContent("Invoice report", title, "All invoices · ${invoices.size}", "Balance due", total.due,
                listOf(PdfLine("Outstanding invoices", invoices.count { it.balance.due != "0.00" }.toString())) + total.lines(),
                "All saved invoices, payments and refunds. The totals exclude work that has yet to be invoiced.")
        }
        is BusinessDocument.ChartReport -> {
            val chart = requireNotNull(spec.charts.getOrNull(request.index)) { "Choose a saved chart." }
            val result = chartResult(app, chart, request.period)
            val limit = if (request.period == null) 498 else 497
            require(result.buckets.size <= limit) {
                "This chart has more than $limit groups. Choose a smaller chart to export every group."
            }
            val rows = buildList {
                add(PdfLine("Measure", chart.describe(spec)))
                request.period?.let { add(PdfLine(it.field.linkedCaption(), it.label)) }
                add(PdfLine("Records", result.count.toString()))
                for (bucket in result.buckets) add(PdfLine(bucket.label, bucket.value))
            }
            PdfContent("Dashboard report", title, "Saved chart · ${chart.name}", chart.metric.label, result.total, rows,
                "This report follows the selected chart and its filters. Amounts on a chart do not establish payment.")
        }
    }
    return content.copy(rows = Collections.unmodifiableList(content.rows.toList()))
}

/** An export belongs to the exact database, path, app revision and record version shown in the review. */
internal class BusinessPdfReview private constructor(
    private val source: AppStore, val app: SavedApp, private val request: BusinessDocument, val content: PdfContent,
) {
    private val live = AtomicBoolean(true)
    fun revoke() { live.set(false) }

    fun save(store: AppStore, write: (ByteArray) -> Unit) {
        require(live.compareAndSet(true, false) && store === source) { REOPEN_PDF }
        require(store.documentContent(app, request) == content) { STALE_PDF }
        val bytes = renderBusinessPdf(content)
        // Drawing can take time. Check the exact snapshot again immediately before opening the destination.
        store.forDesign(app.design(), false) { require(recordVersion(app.id) == app.recordVersion) { STALE_PDF } }
        write(bytes)
    }

    companion object {
        fun prepare(store: AppStore, app: SavedApp, request: BusinessDocument): BusinessPdfReview =
            BusinessPdfReview(store, app, request, store.documentContent(app, request))
    }
}
