package dev.andromancer.launcher

internal const val REPORT_HEADER = """<|im_start|>system
Classify one offline report request."""
internal const val REPORT_GRAMMAR = """root ::= "monthly_billing|all" | "top_customer|all" | "unpaid|all" | "compare_expenses|both_months" | "cycle_length|six_months" | "unsupported"
"""

internal fun reportPrompt(question: String) = """$REPORT_HEADER Return only one code.
monthly_billing|all = chart or group gross revenue or billing by month.
top_customer|all = customer with highest total revenue or billed amount.
unpaid|all = list invoices explicitly marked unpaid.
compare_expenses|both_months = compare spending this month with last month.
cycle_length|six_months = average length of menstrual cycles in the last six months.
For other questions return unsupported. Never answer the question.<|im_end|>
<|im_start|>user
$question<|im_end|>
<|im_start|>assistant
"""

private val reportPatterns = listOf(
    QuestionMeasure.MONTHLY_BILLING to Regex(
        """(?:(?:show|plot|chart|graph)(?: me)? )?(?:my |our |the )?(?:a chart of )?""" +
            """(?:monthly (?:revenue|billing|invoice totals)|(?:revenue|billing|invoice totals) by month)""" +
            """(?: as a (?:chart|graph)| chart)?"""
    ),
    QuestionMeasure.TOP_CUSTOMER to Regex(
        """(?:which (?:customer|client) (?:generated|brought in|accounted for) the most (?:revenue|billing)|""" +
            """which (?:customer|client) (?:was billed the most|had the highest billed total)|""" +
            """who (?:did (?:i|we) bill the most|was (?:my|our) top (?:customer|client) by revenue))"""
    ),
    QuestionMeasure.COMPARE_EXPENSES to Regex(
        """compare (?:my |our )?(?:this month's (?:expenses|spending) (?:with|to|vs) last month(?:'s)?|""" +
            """(?:expenses|spending) (?:for )?this month (?:with|to|vs|and) last month)"""
    ),
    QuestionMeasure.CYCLE_LENGTH to Regex(
        """(?:(?:what is|what's|show|calculate) )?(?:my |the )?(?:average|mean) (?:menstrual )?cycle length """ +
            """(?:over |in |for )?(?:the )?(?:past|last) (?:six|6) months"""
    ),
    QuestionMeasure.UNPAID to Regex(
        """(?:which (?:of )?(?:my |our )?invoices (?:are (?:still )?|remain )unpaid|""" +
            """(?:list|show)(?: me)? (?:my |our |the )?(?:unpaid invoices|invoices marked unpaid)|""" +
            """(?:(?:show|list)(?: me)? (?:the )?customers who|which customers) (?:still )?owe (?:me|us) money)"""
    ),
)

/** Match the whole request so an unknown scope never becomes an all-time read. */
internal fun reportIntent(question: String): RecordIntent? {
    val text = question.lowercase().replace('’', '\'').trimEnd('.', '?', '!')
        .replace(Regex("""\s+"""), " ").removePrefix("please ")
    val measure = reportPatterns.singleOrNull { it.second.matches(text) }?.first ?: return null
    return RecordIntent(measure, requireNotNull(measure.reportPeriod))
}
