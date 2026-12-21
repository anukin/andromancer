package dev.andromancer.launcher

/** Keep the metric, its grouping and its status together until the chart is built. */
// A per-entry calculation is pricing. Only its following reporting clause can request a chart.
private val reportWord = Regex("""\b(?:show|compare|see|display|plot|summari[sz]e|view|graph|reports?|calculate(?! each [a-z -]{1,32} (?:from|using)\b)|charts?|dashboard|analytics)\b""")
private val genericView = Regex("""\b(?:dashboard|analytics|charts?|reports?)\b""")
private val groupRequest = Regex("""\b(?:daily|weekly|monthly|(?:each|by|per) (?:week|month|day)|earnings|revenue|income)\b""")
private val amountWords = Regex("""\b(?:earnings|revenue|fees?|sales|income|totals?|amounts?|charges?|costs?|value)\b""")
internal val businessDimension = Regex("""\bby (product|item|service|description|task|subject|topic|treatment)s?\b""")
private const val REPORT_HINT = "Describe your charts, such as weekly earnings, amounts by customer or entries by status."
private const val ONE_GROUP = "Choose one grouping per chart. For example, request weekly earnings and a separate chart by service."

private enum class ReportPeriod(val label: String, val group: ChartGroup, pattern: String) {
    DAY("Daily", ChartGroup.FIELD, "daily|(?:by|per|each) (?:day|date)"),
    WEEK("Weekly", ChartGroup.WEEK, "weekly|(?:by|per|each) week"),
    MONTH("Monthly", ChartGroup.MONTH, "monthly|(?:by|per|each) month");
    val pattern = Regex("""\b(?:$pattern)\b""")
}

/** Checks that do not depend on generated field names also run before inference. */
internal fun reportQuery(text: String): String? {
    // “Invoices for each class” describes ownership. It doesn't request a chart.
    val first = listOfNotNull(reportWord.find(text), groupRequest.find(text)).minOfOrNull { it.range.first }
        ?: return null
    val query = text.substring(first)
    val generic = genericView.containsMatchIn(query)
    if (!generic && !groupRequest.containsMatchIn(query) &&
        !Regex("""\b(?:by|average|mean|per|for each|yearly|quarterly)\b""").containsMatchIn(query)) return null
    require(!Regex("""\b(?:annual|annually|yearly|quarterly|yesterday|tomorrow|today|previous|last|this (?:week|day|month)|rolling|moving|growth|forecast|median|margin|retention|cancell?ed|pending|booked|unpaid|outstanding|overdue|gross|unique|distinct|top)\b""")
        .containsMatchIn(query)) { REPORT_HINT }
    return query
}

internal fun BusinessBrief.withAnalytics(spec: LinkedSpec): LinkedSpec {
    val query = reportQuery(request.lowercase()) ?: return spec
    val generic = genericView.containsMatchIn(query)
    val owners = "(?:customers?|clients?|owners?|members?|students?|${Regex.escape(linkedEntity(spec.parents))}s?)"
    val ownerPattern = Regex("""\b(?:by|per|for each) $owners\b""")
    val entryPattern = Regex("""\b(?:entries|visits?|bookings?|appointments?|orders?|${Regex.escape(spec.children.lowercase())})\b""")
    val status = RuleCondition("status", RuleComparison.EQ, policy.trigger)
    val completed = Regex("""\b${Regex.escape(policy.trigger)}\b""")
    val measure = requireNotNull(spec.formula) { "Choose a formula before asking for amount charts." }.let { formula ->
        if (spec.childFields.any { it.name == formula }) formula else CALCULATED_AMOUNT
    }
    val charts = mutableListOf<LinkedChart>()
    for (part in query.split(Regex("""\s+(?:and|plus|also)\s+|[,.;!?]""")).map(String::trim).filter(String::isNotEmpty)) {
        val periods = ReportPeriod.entries.filter { it.pattern.containsMatchIn(part) }
        val byOwner = ownerPattern.containsMatchIn(part)
        val byStatus = Regex("""\bby status\b""").containsMatchIn(part)
        val byField = businessDimension.find(part)?.groupValues?.get(1)
        val average = Regex("""\b(?:average|mean)\b""").containsMatchIn(part)
        val count = Regex("""\b(?:counts?|number of|how many)\b""").containsMatchIn(part)
        val invoice = Regex("""\b(?:invoices?|invoiced|billing)\b""").containsMatchIn(part)
        val amount = amountWords.containsMatchIn(part)
        val entry = entryPattern.containsMatchIn(part)
        val qualifications = listOf(byStatus, byOwner, byField != null).count { it }
        require(qualifications + periods.size <= 1 && Regex("""\b(?:by|per|for each)\b""").findAll(part).count() <= 1) { ONE_GROUP }
        if (periods.isEmpty() && qualifications == 0 && !average) {
            require(!Regex("""\b(?:by|per|earnings|revenue|income|counts?)\b""").containsMatchIn(part)) { REPORT_HINT }
            continue
        }
        require(!(average && count) && (amount || entry || count || byStatus || invoice || genericView.containsMatchIn(part))) {
            REPORT_HINT
        }
        val period = periods.singleOrNull()
        val group = when {
            period != null -> period.group
            byOwner -> if (invoice) ChartGroup.ROOT else ChartGroup.OWNER
            byField != null || byStatus -> ChartGroup.FIELD
            else -> ChartGroup.ALL
        }
        val field = when {
            period != null -> "date"
            byStatus -> "status"
            else -> byField
        }
        require(!invoice || spec.details != null && !byStatus && byField == null && !completed.containsMatchIn(part)) {
            "Group issued invoices by date or by owner."
        }
        if (byField != null) require(spec.childFields.any { it.name == byField && it.type == ArgumentType.TEXT }) {
            "Include the $byField field to group amounts by it."
        }
        val metric = when {
            average -> ChartMetric.AVERAGE
            count || !invoice && !amount && (entry || byStatus) -> ChartMetric.COUNT
            else -> ChartMetric.SUM
        }
        val value = when {
            metric == ChartMetric.COUNT -> null
            invoice -> "amount"
            else -> measure
        }
        val filter = status.takeIf { !invoice && !byStatus && (value != null || completed.containsMatchIn(part)) }
        val metricLabel = when {
            invoice && average -> "average invoice"
            invoice && count -> "invoice count"
            invoice -> "invoices"
            average -> "average amount"
            value == null -> "entries"
            period == null -> "amounts"
            spec.formula == "cost" -> "costs"
            else -> "earnings"
        }
        val name = if (period != null) "${period.label} $metricLabel" else {
            val title = metricLabel.replaceFirstChar(Char::uppercaseChar)
            when {
                byStatus -> "$title by status"
                byOwner -> "$title by owner"
                byField != null -> "$title by $byField"
                else -> title
            }
        }
        charts += LinkedChart(name, if (invoice) LinkedLevel.DETAILS else LinkedLevel.CHILDREN,
            metric, value, group, field, filter, if (byStatus) ChartStyle.TABLE else ChartStyle.BARS)
    }
    if (charts.isEmpty() && generic) {
        charts += LinkedChart("Weekly totals", LinkedLevel.CHILDREN, ChartMetric.SUM, measure, ChartGroup.WEEK, "date", status)
        charts += LinkedChart("Entries by status", LinkedLevel.CHILDREN, ChartMetric.COUNT, group = ChartGroup.FIELD,
            groupField = "status", style = ChartStyle.TABLE)
        if (spec.details != null) charts += LinkedChart("Invoices by owner", LinkedLevel.DETAILS,
            ChartMetric.SUM, "amount", ChartGroup.ROOT)
    }
    require(charts.isNotEmpty()) { REPORT_HINT }
    // Show completed work first, then issued amounts, breakdowns and ungrouped summaries.
    return spec.copy(charts = charts.sortedBy {
        when {
            it.groupField == "date" && it.level == LinkedLevel.CHILDREN -> 0
            it.groupField == "date" -> 1
            it.group != ChartGroup.ALL -> 2
            else -> 3
        }
    })
}
