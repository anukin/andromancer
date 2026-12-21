package dev.andromancer.launcher

/** Explicit inputs for a reviewed write. App, revision, fields and any existing row are bound locally later. */
internal sealed interface EntryRequest {
    val target: String?

    data class Payment(val customer: String, val status: String, override val target: String?) : EntryRequest
    data class Correction(val position: Int, override val target: String, val changes: Record) : EntryRequest
    data class Invoice(
        val customer: String, val job: String, val quantity: String, val price: String, val date: String,
        override val target: String?,
    ) : EntryRequest
}

private enum class EntryGrammar(prefix: String, val hint: String) {
    PAYMENT("""^mark +.*\binvoices?\b""", "Try “Mark Reed’s last invoice as paid in Dated invoices”. Use paid or unpaid."),
    CORRECTION("""^(?:change|edit|update|correct) +entry\b""",
        "Try “Change entry 42 in Dated invoices: price=15,job=Design”. Use each field once."),
    INVOICE("""^invoice +.*\b(?:for|at)\b""", "Try “Invoice Reed for 3 prints at 12.50 on 2026-02-14 in Dated invoices”.");

    val start = Regex(prefix, RegexOption.IGNORE_CASE)
}

private val please = Regex("""^please,? +""", RegexOption.IGNORE_CASE)
private val markInvoice = Regex("""mark (.+)['’]s (?:last|latest) invoice as (paid|unpaid)""", RegexOption.IGNORE_CASE)
private val issueInvoice = Regex("""invoice (.+?) for (\S+) (.+?) at (\S+) on (\S+)""", RegexOption.IGNORE_CASE)
private val changeEntry = Regex(
    """(?:change|edit|update|correct) entry ([1-9][0-9]{0,4}) in ([^:]+): *(.+)""", RegexOption.IGNORE_CASE,
)
private val entryField = Regex("""([a-zA-Z][a-zA-Z0-9_]{0,23}) *= *([^=]+)""")
internal fun isEntryCorrection(input: String) = changeEntry.matches(input.trim().replaceFirst(please, ""))
private val embeddedRequest = Regex(
    """(?:\b(?:and|then|also)\s+|[,;]\s*)(?:please\s+)?(?:mark\s+[^;,]*\binvoices?\b|""" +
        """(?:change|edit|update|correct)\s+entry\b|invoice\s+[^;,]*\bfor\b|""" +
        """(?:what|how)\s+about\b|(?:bill|invoice)\s+(?:them\b|[^;,]*\b(?:each|per unit|per item|deduct)\b)|""" +
        """(?:do\s+(?:we|i|you)\s+have|is\s+there)\s+(?:enough\s+(?:stock|inventory)\b|[^;,]*\bin stock\b))""",
    RegexOption.IGNORE_CASE,
)
private val entryTitle = Regex("""[A-Za-z][A-Za-z0-9 '-]{0,47}""")
private val entryLabel = Regex("""[\p{L}\p{N}][\p{L}\p{M}\p{N} '’-]{0,119}""")
private val ambiguous = Regex(
    """\b(?:and|or|nor|then|also|instead|except|unless|if|neither|without|not|no|never|\p{L}+n['’]t)\b|[;&]|[.!?] +""",
    RegexOption.IGNORE_CASE,
)
private val ambiguousLabel = Regex(
    """(?:^| )(?:for|at|on|in|invoice|invoices|everyone|every|all|both|each|him|her|them|it)(?: |$)""",
    RegexOption.IGNORE_CASE,
)

private fun String.entryTarget(hint: String) = also {
    require(entryTitle.matches(it) && it == it.trim() && !it.contains(" in ", ignoreCase = true)) { hint }
}

private fun String.entryName(hint: String) = also {
    require(entryLabel.matches(it) && it == it.trim() && !ambiguousLabel.containsMatchIn(it)) { hint }
}

/** No fallback from an incomplete or compound write to a shorter, executable command. */
internal fun parseEntryRequest(input: String): EntryRequest? {
    val raw = input.trim().replaceFirst(please, "")
    require(!embeddedRequest.containsMatchIn(raw)) { "Ask for one entry change at a time." }
    val grammar = EntryGrammar.entries.firstOrNull { it.start.containsMatchIn(raw) } ?: return null
    val hint = grammar.hint
    require(input.length <= 512 && raw.isDisplayText(512)) { hint }
    if (grammar == EntryGrammar.INVOICE && (raw.endsWith('?') || recordQuestion(raw) != null)) return null
    require(!ambiguous.containsMatchIn(raw)) { hint }
    if (grammar == EntryGrammar.CORRECTION) {
        // Preserve the exact spelling and final punctuation of text values. The saved form checks their types.
        val (number, title, values) = requireNotNull(changeEntry.matchEntire(raw)) { hint }.destructured
        val position = number.toInt()
        require(position in 1..MAX_STORED_ROWS) { hint }
        val changes = buildMap {
            for (part in values.split(',')) {
                val (key, value) = requireNotNull(entryField.matchEntire(part.trim())) { hint }.destructured
                val name = key.lowercase()
                require(name != "position" && name !in this && size < MAX_FIELDS &&
                    value.isDisplayText(MAX_ITEM_LENGTH)) { hint }
                put(name, value)
            }
        }
        return EntryRequest.Correction(position, title.entryTarget(hint), changes)
    }

    val parts = raw.removeSuffix(".").split(" in ", ignoreCase = true)
    require(parts.size <= 2) { hint }
    val target = parts.getOrNull(1)?.entryTarget(hint)
    if (grammar == EntryGrammar.PAYMENT) {
        val (customer, status) = requireNotNull(markInvoice.matchEntire(parts.first())) { hint }.destructured
        val value = status.lowercase()
        require(value == "paid" || value == "unpaid") { hint }
        return EntryRequest.Payment(customer.entryName(hint), value, target)
    }
    val (customer, quantity, job, price, date) =
        requireNotNull(issueInvoice.matchEntire(parts.first())) { hint }.destructured
    // Validate the closed numeric/date format here. Preserve typed values for the saved form's own rules.
    try {
        val count = RecordField("quantity", ArgumentType.DECIMAL).normalize(quantity)
        require(count != "0.00")
        RecordField("price", ArgumentType.DECIMAL).normalize(price)
        RecordField("date", ArgumentType.DATE).normalize(date)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException(hint)
    }
    return EntryRequest.Invoice(customer.entryName(hint), job.entryName(hint), quantity, price, date, target)
}
