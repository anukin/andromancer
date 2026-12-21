package dev.andromancer.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LedgerRoute(val invoice: InvoicePath? = null)
private const val LEDGER_PAGE = 10
private const val LOCAL_ONLY = "Record money that already changed hands. No money moves."

@Composable
private fun BalanceLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = Soft, modifier = Modifier.weight(1f))
        Text(value, color = White, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BalanceCard(balance: LedgerBalance, caption: String) {
    ToolCard {
        Text(caption, color = Mint, fontWeight = FontWeight.Medium)
        Text("Balance due", color = Soft)
        Text(balance.due, color = White, fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
        HorizontalDivider(color = Hairline)
        BalanceLine("Invoiced", balance.invoiced)
        BalanceLine("Payments", balance.paid)
        BalanceLine("Refunds", balance.refunded)
        BalanceLine("Net collected", balance.net)
    }
}

@Composable
private fun LedgerPages(offset: Int, count: Int, enabled: Boolean, move: (Int) -> Unit) {
    if (count <= LEDGER_PAGE) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { move(offset - LEDGER_PAGE) }, enabled = enabled && offset >= LEDGER_PAGE) { Text("Previous") }
        Text("${offset + 1}–${minOf(offset + LEDGER_PAGE, count)} of $count", color = Soft)
        TextButton(onClick = { move(offset + LEDGER_PAGE) },
            enabled = enabled && offset + LEDGER_PAGE < count) { Text("Next") }
    }
}

internal fun InvoiceLedger.ownerCaption(spec: LinkedSpec) = owner.values.getValue(spec.parentFields.first().name)
internal fun InvoiceLedger.childCaption(spec: LinkedSpec) = child.values.getValue(spec.childFields.first().name)
internal fun InvoiceLedger.invoiceCaption() = invoice.values.getValue("label")

@Composable
private fun InvoiceHeading(spec: LinkedSpec, ledger: InvoiceLedger) {
    Text("${ledger.ownerCaption(spec)} · #${ledger.owner.id}", color = White,
        fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
    Text("${spec.children} · ${ledger.childCaption(spec)} · #${ledger.child.id}", color = Soft)
    val date = ledger.invoice.values["date"]?.let { " · $it" }.orEmpty()
    Text("Invoice #${ledger.invoice.id} · ${ledger.invoiceCaption()}$date", color = Mint)
}

@Composable
private fun PaymentReviewCard(work: Workspace, preview: PaymentReview, back: () -> Unit, saved: () -> Unit) {
    val event = preview.entry
    val payment = event.kind == PaymentKind.PAYMENT
    ToolCard {
        Text(event.amount, color = White, fontSize = 31.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold)
        Text("${event.method.label} · ${event.date}", color = Soft)
        HorizontalDivider(color = Hairline)
        BalanceLine("Due before", preview.ledger.balance.due)
        BalanceLine("Due after", preview.after.due)
        BalanceLine("Net collected after", preview.after.net)
    }
    Text(LOCAL_ONLY, color = White, lineHeight = 22.sp)
    Text("The invoice and this entry will be locked. Corrections need another entry.", color = Soft, lineHeight = 22.sp)
    if (!payment) Text("This refund reopens that amount on the invoice.", color = Soft)
    ToolButton(if (payment) "Save payment" else "Save refund", !work.saving, primary = true) {
        work.savePayment(preview, saved)
    }
    ToolButton("Edit entry", !work.saving, click = back)
}

private class PaymentDraft(value: String) {
    var amount by mutableStateOf("")
    var day by mutableStateOf(value)
    var method by mutableStateOf<PaymentMethod?>(null)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaymentFields(work: Workspace, app: SavedApp, ledger: InvoiceLedger, kind: PaymentKind, draft: PaymentDraft) {
    val payment = kind == PaymentKind.PAYMENT
    val available = if (payment) ledger.balance.due else ledger.balance.net
    val amount = draft.amount
    val day = draft.day
    val method = draft.method
    Text(if (payment) "Due · $available" else "Available to refund · $available", color = Mint, fontSize = 20.sp)
    Text(LOCAL_ONLY, color = Soft, lineHeight = 22.sp)
    OutlinedTextField(amount, { if (it.length <= 12) draft.amount = it }, label = { Text("Amount") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !work.saving)
    OutlinedTextField(day, { if (it.length <= 10) draft.day = it }, label = { Text("Date · YYYY-MM-DD") },
        singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !work.saving)
    Text("Method used", color = Soft)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in PaymentMethod.entries) {
            FilterChip(selected = method == option, enabled = !work.saving,
                onClick = { draft.method = option }, label = { Text(option.label) })
        }
    }
    ToolButton(if (payment) "Review payment" else "Review refund",
        !work.saving && method != null && amount.isNotBlank() && day.isNotBlank(), primary = true) {
        work.reviewPayment(app, ledger.path, PaymentEntry(kind, requireNotNull(method), day, amount))
    }
}

@Composable
private fun PaymentHistory(ledger: InvoiceLedger, enabled: Boolean, receipt: (Int) -> Unit) {
    val events = ledger.entries
    if (events.isEmpty()) {
        Text("No payments recorded yet.", color = Soft)
        return
    }
    var offset by remember(ledger.path, events.size) { mutableIntStateOf(0) }
    Text("History · ${events.size}", fontWeight = FontWeight.Medium, fontSize = 20.sp, color = White)
    for (i in offset until minOf(offset + LEDGER_PAGE, events.size)) {
        val event = events[events.lastIndex - i]
        val label = if (event.kind == PaymentKind.PAYMENT) "Payment" else "Refund"
        ToolCard {
            BalanceLine("$label · ${events.size - i}", event.amount)
            Text("${event.method.label} · ${event.date}", color = Soft)
            val number = events.size - i
            ToolButton("Receipt PDF · $number", enabled) { receipt(number) }
        }
    }
    LedgerPages(offset, events.size, enabled) { offset = it }
}

@Composable
internal fun LedgerScreen(work: Workspace, app: SavedApp, start: LedgerRoute, leave: () -> Unit) {
    val spec = requireNotNull(app.definition.linked)
    var selected by remember(start) { mutableStateOf(start.invoice) }
    var kind by remember(selected) { mutableStateOf<PaymentKind?>(null) }
    var openOnly by remember { mutableStateOf(false) }
    var offset by remember(openOnly) { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var rows by remember(app, start, refresh) { mutableStateOf<List<InvoiceLedger>?>(null) }
    var issue by remember(app, start, refresh) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, start, refresh) {
        try {
            rows = withContext(Dispatchers.IO) {
                if (start.invoice != null) listOf(work.store.invoiceLedger(app, start.invoice))
                else work.store.invoiceLedgers(app)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            issue = "Couldn’t read these invoices. Reopen the app if the records changed."
        }
    }
    var document by remember(app, selected) { mutableStateOf<BusinessDocument?>(null) }
    val export = document
    if (export != null) {
        BusinessPdfScreen(work, app, export) { document = null }
        return
    }
    val preview = work.paymentReview?.takeIf { it.app === app && it.ledger.path == selected }
    fun close() { work.dismissPayment(); leave() }
    fun back() {
        work.dismissPayment()
        when {
            preview != null -> Unit
            kind != null -> kind = null
            selected != null && start.invoice == null -> selected = null
            else -> leave()
        }
    }
    val draft = remember(selected, kind) { PaymentDraft(work.today.toString()) }
    val pay = kind == PaymentKind.PAYMENT
    val title = when {
        preview != null -> if (pay) "Review payment" else "Review refund"
        kind != null -> if (pay) "Record payment" else "Record refund"
        selected != null -> "Invoice activity"
        else -> "Invoices & balances"
    }
    ToolPage(title, work, back = ::back, issue = issue ?: work.error, close = ::close) {
        Text(app.definition.title, color = Mint)
        val all = rows
        val enabled = !work.saving
        val entry = kind
        when {
            issue != null -> ToolButton("Read invoices again", enabled) { refresh++ }
            all == null -> Text("Loading invoices…", color = Soft)
            selected == null -> {
                val outstanding = remember(all) { all.filter { it.balance.due != "0.00" } }
                val matches = if (openOnly) outstanding else all
                val sum = remember(matches) { matches.ledgerTotals() }
                BalanceCard(sum, if (openOnly) "Outstanding · ${matches.size}" else "All invoices · ${all.size}")
                ToolButton(if (openOnly) "Show all invoices" else "Outstanding only · ${outstanding.size}", enabled) {
                    openOnly = !openOnly
                }
                if (!openOnly && all.isNotEmpty()) ToolButton("Invoice report PDF", enabled) {
                    document = BusinessDocument.InvoiceReport
                }
                if (matches.isEmpty()) Text(if (openOnly) "No balances due." else
                    "Add an invoice from a record in ${spec.children} to track payments.", color = Soft)
                for (ledger in matches.subList(offset.coerceAtMost(matches.size), minOf(matches.size, offset + LEDGER_PAGE))) {
                    ToolCard {
                        InvoiceHeading(spec, ledger)
                        BalanceLine(ledger.balance.status, "Due · ${ledger.balance.due}")
                        ToolButton("Open invoice #${ledger.invoice.id}", enabled) { selected = ledger.path }
                    }
                }
                LedgerPages(offset, matches.size, enabled) { offset = it }
            }
            else -> {
                val ledger = remember(all, selected) { all.singleOrNull { it.path == selected } }
                if (ledger == null) Text("Reopen this invoice from its original record.", color = Soft)
                else {
                    InvoiceHeading(spec, ledger)
                    if (entry != null) {
                        if (preview == null) PaymentFields(work, app, ledger, entry, draft)
                        else PaymentReviewCard(work, preview, ::back) { kind = null }
                    } else {
                        BalanceCard(ledger.balance, ledger.balance.status)
                        if (ledger.balance.due != "0.00")
                            ToolButton("Record payment", enabled, primary = true) { kind = PaymentKind.PAYMENT }
                        if (ledger.balance.net != "0.00")
                            ToolButton("Record refund", enabled) { kind = PaymentKind.REFUND }
                        ToolButton("Invoice PDF", enabled) { document = BusinessDocument.Invoice(ledger.path) }
                        PaymentHistory(ledger, enabled) { number -> document = BusinessDocument.Receipt(ledger.path, number) }
                    }
                }
            }
        }
    }
}
