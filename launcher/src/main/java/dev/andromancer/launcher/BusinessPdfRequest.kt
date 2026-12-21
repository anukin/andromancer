package dev.andromancer.launcher

private const val DOCUMENT = "(?:(?:payment |refund )?receipts?|invoices?|reports?|dashboard|charts?)"
private val pdfClause = Regex(
    """(?:^|(?<=[.!?;])\s+)(?:(?:let me |manually )?(?:export|save|make|create|download|include) (?:the |a |an )?)($DOCUMENT(?:(?:, (?:and )?| and | & )$DOCUMENT)*) (?:as |to )(?:a |an )?(?:local )?pdfs?(?=[.!?;]|$)""",
    RegexOption.IGNORE_CASE,
)
private val pdfName = Regex("""\bpdfs?\b""", RegexOption.IGNORE_CASE)

/** A manual PDF request can supply an invoice screen or default charts, never a grant or a destination. */
internal fun localDocumentRequests(message: String): String {
    if (!pdfName.containsMatchIn(message)) return message
    val result = pdfClause.replace(message) { match ->
        val labels = match.groupValues[1].lowercase()
        val billing = "invoice" in labels || "receipt" in labels
        val analytics = "report" in labels || "chart" in labels || "dashboard" in labels
        listOfNotNull(if (billing) "Keep invoices" else null, if (analytics) "Dashboard" else null)
            .joinToString(". ", prefix = if (match.range.first == 0) "" else " ")
    }
    require(!pdfName.containsMatchIn(result)) {
        "Request a manual export in its own sentence, such as “Export invoices and receipts as PDFs”."
    }
    return result
}
