package dev.andromancer.launcher

import java.math.BigDecimal

internal const val MAX_PAYMENT_EVENTS = 10_000
internal enum class PaymentKind { PAYMENT, REFUND }
internal enum class PaymentMethod(val label: String) {
    CASH("Cash"), CARD("Card"), TRANSFER("Transfer"), OTHER("Other"),
}

internal data class PaymentEntry(
    val kind: PaymentKind, val method: PaymentMethod, val date: String, val amount: String,
)

internal data class InvoicePath(val owner: Long, val child: Long, val invoice: Long)

internal data class InvoiceLedger(
    val owner: LinkedRow, val child: LinkedRow, val invoice: LinkedRow, val entries: List<PaymentEntry>,
) {
    val path get() = InvoicePath(owner.id, child.id, invoice.id)
    val balance = ledgerBalance(invoice.values, entries)
}

internal data class LedgerBalance(
    val invoiced: String, val paid: String, val refunded: String, val net: String, val due: String,
) {
    val status get() = when {
        due == "0.00" && invoiced == "0.00" -> "No charge"
        due == "0.00" -> "Paid"
        net != "0.00" -> "Part paid"
        refunded != "0.00" -> "Refunded"
        else -> "Unpaid"
    }
}

private val amountField = RecordField("amount", ArgumentType.DECIMAL)
private val dateField = RecordField("date", ArgumentType.DATE)

// Existing compatible invoices gain the ledger without rewriting their schema or granting any permission.
internal val LinkedSpec.supportsPayments: Boolean
    get() = details?.let {
        it.label.equals("Invoices", ignoreCase = true) && it.formula == "amount" && it.rule == null &&
            RecordField("label", ArgumentType.TEXT) in it.fields && amountField in it.fields &&
            it.fields.none { field -> field.name == "date" && field != dateField }
    } == true

internal fun PaymentEntry.normalized(): PaymentEntry {
    val value = amountField.normalize(amount)
    require(value != "0.00") { "Enter a positive amount." }
    return copy(date = dateField.normalize(date), amount = value)
}

private fun BigDecimal.currencyUnits() = setScale(2).toPlainString()

/** Validate every prefix. Sorting after the fact could turn a refund before its payment into a valid balance. */
internal fun ledgerBalance(invoice: Record, entries: List<PaymentEntry>): LedgerBalance {
    require(entries.size <= MAX_PAYMENT_EVENTS) { "Too many payment records." }
    val total = requireNotNull(invoice["amount"]) { "An invoice needs an amount." }
    require(amountField.normalize(total) == total) { "Check the invoice amount." }
    var lastDate = invoice["date"]?.let(dateField::normalize)
    val billed = total.toBigDecimal()
    var paid = BigDecimal.ZERO
    var refunded = BigDecimal.ZERO
    for (event in entries) {
        require(event.normalized() == event) { "Check the saved payment." }
        require(lastDate == null || event.date >= lastDate) {
            "Choose a date on or after the invoice and the latest entry."
        }
        lastDate = event.date
        when (event.kind) {
            PaymentKind.PAYMENT -> {
                paid += event.amount.toBigDecimal()
                require(paid - refunded <= billed) { "The payment exceeds the balance due." }
            }
            PaymentKind.REFUND -> {
                refunded += event.amount.toBigDecimal()
                require(refunded <= paid) { "The refund exceeds the amount collected." }
            }
        }
    }
    val net = paid - refunded
    return LedgerBalance(total, paid.currencyUnits(), refunded.currencyUnits(), net.currencyUnits(),
        (billed - net).currencyUnits())
}

internal fun Iterable<InvoiceLedger>.ledgerTotals(): LedgerBalance {
    fun sum(field: (LedgerBalance) -> String) = sumOf { field(it.balance).toBigDecimal() }.currencyUnits()
    return LedgerBalance(sum { it.invoiced }, sum { it.paid }, sum { it.refunded }, sum { it.net }, sum { it.due })
}
