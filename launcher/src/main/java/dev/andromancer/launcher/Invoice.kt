package dev.andromancer.launcher

/** Resolve business roles independently of the model's pdf(...) and product(...) arguments. */
internal data class InvoiceColumns(val recipient: String, val quantity: String, val price: String)

// A supplier can appear on several customers' invoices. Never infer that the
// supplier is the billed party, even when the customer number has a different type.
private val recipients = setOf("customer", "client", "buyer", "recipient", "billto")
private val identifiers = setOf("", "name", "id", "number", "no", "num", "code", "identifier", "ref")
private val quantities = setOf("quantity", "qty", "units", "copies", "pieces", "hours", "weight", "count", "duration")
private val prices = setOf("unit_price", "price", "unit_cost", "cost", "rate", "hourly_rate", "unit_rate")
private val computed = setOf("line_total", "linetotal", "grand_total", "grandtotal", "subtotal", "sub_total", "total")

internal fun invoiceColumns(fields: List<RecordField>): InvoiceColumns? {
    val recipient = fields.singleOrNull { field ->
        val name = field.name.replace("_", "")
        recipients.any { role -> name.startsWith(role) && name.removePrefix(role) in identifiers }
    }?.takeIf { it.type == ArgumentType.TEXT }?.name ?: return null
    val numbers = fields.filter { it.type == ArgumentType.DECIMAL }.map { it.name }
    // The PDF supports one quantity and one price. Additional numeric fields
    // such as tax or acquisition cost are not part of the supported calculation.
    if (numbers.size != 2) return null
    val quantity = numbers.singleOrNull { it.removePrefix("number_of_") in quantities } ?: return null
    val price = numbers.singleOrNull { it in prices || it.startsWith("price_per_") || it.startsWith("rate_per_") }
        ?: return null
    return InvoiceColumns(recipient, quantity, price)
}

// Do not make existing SQLite definitions unreadable. Check before preview and again at export.
internal fun invoiceIssue(design: Definition): String? {
    val spec = design.form ?: return null
    val key = spec.pdf ?: return null
    if (spec.adjust != null) return "A PDF invoice must not change inventory."
    if (design.fields.any { it.name in computed }) {
        return "Remove editable totals. The invoice calculates them from each line."
    }
    val columns = invoiceColumns(design.fields)
        ?: return "Use one customer, one quantity and one unit price field for the invoice."
    if (key != columns.recipient || (spec.group != null && spec.group != columns.recipient)) {
        return "Use pdf(${columns.recipient}) and group(${columns.recipient}) to keep customers separate."
    }
    val product = spec.metrics.singleOrNull { it.op == "product" }
    if (product?.args?.toSet() != setOf(columns.quantity, columns.price)) {
        return "Use product(${columns.quantity},${columns.price}) for the line totals."
    }
    return null
}
