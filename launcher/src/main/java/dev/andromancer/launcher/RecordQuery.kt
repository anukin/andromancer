package dev.andromancer.launcher

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.atomic.AtomicBoolean

/** The model can propose only a calculation and period. Bind all fields locally. */
internal enum class QuestionMeasure(val wire: String, val reportPeriod: QuestionPeriod? = null) {
    INVOICE("invoice"), EXPENSES("expenses"), SUM("sum"), COUNT("count"),
    MONTHLY_BILLING("monthly_billing", QuestionPeriod.ALL),
    TOP_CUSTOMER("top_customer", QuestionPeriod.ALL),
    UNPAID("unpaid", QuestionPeriod.ALL),
    COMPARE_EXPENSES("compare_expenses", QuestionPeriod.BOTH_MONTHS),
    CYCLE_LENGTH("cycle_length", QuestionPeriod.SIX_MONTHS);

    val billing get() = this == INVOICE || this == MONTHLY_BILLING || this == TOP_CUSTOMER || this == UNPAID
}

internal enum class QuestionPeriod(val wire: String, val label: String) {
    TODAY("today", "Today"), YESTERDAY("yesterday", "Yesterday"),
    THIS_WEEK("this_week", "This week to date"), LAST_WEEK("last_week", "Last week"),
    THIS_MONTH("this_month", "This month to date"), LAST_MONTH("last_month", "Last month"),
    THIS_YEAR("this_year", "This year to date"), LAST_YEAR("last_year", "Last year"),
    ALL("all", "All dates"),
    BOTH_MONTHS("both_months", "Last month and this month to date"),
    SIX_MONTHS("six_months", "Last six months");

    fun dates(today: LocalDate, weekStart: DayOfWeek): ClosedRange<LocalDate>? {
        val week = today.with(TemporalAdjusters.previousOrSame(weekStart))
        val month = today.withDayOfMonth(1)
        val year = today.withDayOfYear(1)
        return when (this) {
            TODAY -> today..today
            YESTERDAY -> today.minusDays(1)..today.minusDays(1)
            THIS_WEEK -> week..today
            LAST_WEEK -> week.minusWeeks(1)..week.minusDays(1)
            THIS_MONTH -> month..today
            LAST_MONTH -> month.minusMonths(1)..month.minusDays(1)
            THIS_YEAR -> year..today
            LAST_YEAR -> year.minusYears(1)..year.minusDays(1)
            ALL -> null
            BOTH_MONTHS -> month.minusMonths(1)..today
            SIX_MONTHS -> today.minusMonths(6).plusDays(1)..today
        }
    }
}

internal data class RecordIntent(
    val measure: QuestionMeasure,
    val period: QuestionPeriod,
    val field: String? = null,
    val category: String? = null,
)

/** An immutable, reviewable read of one measure in one specific saved app revision. */
internal data class RecordQuery(
    val source: SavedDesign,
    val intent: RecordIntent,
    val metric: Metric,
    val dateField: String?,
    val today: LocalDate,
    val weekStart: DayOfWeek,
) {
    val dates get() = intent.period.dates(today, weekStart)
}

internal data class ReportItem(val label: String, val entries: Int, val value: String?, val date: String? = null)
internal data class Aggregate(val entries: Int, val value: String?, val items: List<ReportItem> = emptyList())

/** A UI approval is spent at the storage boundary, even if the query fails. */
internal class RecordPermit(private val query: RecordQuery) {
    private val available = AtomicBoolean(true)
    fun revoke() = available.set(false)
    fun consume(): RecordQuery {
        require(available.compareAndSet(true, false)) { "This approval has expired. Ask again." }
        return query
    }
}

private val invoiceDates = setOf("date", "day", "invoice_date", "issued", "issue_date", "issued_on", "billing_date")
internal fun RecordField.isInvoiceDate() = type == ArgumentType.DATE && name in invoiceDates
private val expenseFields = expenseTracker().fields
private val periodName = Regex("""(?:my )?(?:menstrual )?(?:periods?|cycles?)(?: tracker| log| calendar)?""")

// An interval formula alone also describes car maintenance. Older generated trackers
// must have a recognizable title and use the same single date for both operations.
private fun Definition.cycleMetric(): Metric? {
    if (isPeriodTracker(this)) return FormCatalog.metric("meanDays", listOf(PERIOD_START))
    val spec = form ?: return null
    if (!periodName.matches(title.lowercase()) || spec.pdf != null || spec.adjust != null) return null
    val start = fields.singleOrNull { it.type == ArgumentType.DATE }?.name ?: return null
    if (spec.metrics.none { it.op == "forecast" && it.args == listOf(start) }) return null
    return spec.metrics.singleOrNull { it.op == "meanDays" && it.args == listOf(start) }
}

internal fun Definition.paymentField(): String? = fields.singleOrNull {
    it.name in setOf("status", "payment_status")
}?.takeIf { it.type == ArgumentType.TEXT }?.name

private fun RecordIntent.metrics(definition: Definition): List<Metric> {
    val fields = definition.fields
    if (fields.isEmpty() || invoiceIssue(definition) != null) return emptyList()
    val spec = definition.form
    if (category != null && (measure != QuestionMeasure.EXPENSES || !category.isDisplayText(MAX_ITEM_LENGTH))) {
        return emptyList()
    }
    if (field != null && measure != QuestionMeasure.SUM) return emptyList()
    val required = measure.reportPeriod
    if (required != null && period != required) return emptyList()
    if (required == null && (period == QuestionPeriod.BOTH_MONTHS || period == QuestionPeriod.SIX_MONTHS)) return emptyList()
    fun sum(name: String) = FormCatalog.metric("sum", listOf(name))
    return when (measure) {
        QuestionMeasure.COUNT -> listOf(FormCatalog.metric("count", emptyList()))
        QuestionMeasure.INVOICE, QuestionMeasure.MONTHLY_BILLING, QuestionMeasure.TOP_CUSTOMER, QuestionMeasure.UNPAID -> {
            if (spec?.pdf == null) emptyList()
            else if (measure == QuestionMeasure.UNPAID && definition.paymentField() == null) emptyList()
            else spec.metrics.filter { it.op == "product" }
        }
        QuestionMeasure.CYCLE_LENGTH -> listOfNotNull(definition.cycleMetric())
        QuestionMeasure.EXPENSES, QuestionMeasure.COMPARE_EXPENSES -> {
            // Only the built-in record type has a spending role. A custom sales log can
            // have exactly these columns, but is eligible only for a neutral field sum.
            if (definition.kind == "records" && fields == expenseFields) {
                listOf(sum("amount"))
            } else emptyList()
        }
        QuestionMeasure.SUM -> {
            val name = if (field == "amounts" && fields.none { it.name == field }) "amount" else field
            fields.filter {
                it.type == ArgumentType.DECIMAL && it.name != spec?.budgetField &&
                    (name == null || it.name == name)
            }.map { sum(it.name) }
        }
    }
}

internal data class QueryOptions(val choices: List<RecordQuery>, val missingDates: Boolean)

internal fun recordQueries(
    designs: List<SavedDesign>, intent: RecordIntent, today: LocalDate, weekStart: DayOfWeek,
): QueryOptions {
    var missing = false
    val choices = buildList {
        for (design in designs) {
            val definition = validateDefinition(design.definition)
            val metrics = intent.metrics(definition)
            if (metrics.isEmpty()) continue
            val needDate = intent.period != QuestionPeriod.ALL ||
                intent.measure == QuestionMeasure.MONTHLY_BILLING || intent.measure == QuestionMeasure.UNPAID
            val dates = if (!needDate) listOf(null) else {
                definition.fields.filter { it.type == ArgumentType.DATE &&
                    (!intent.measure.billing || it.isInvoiceDate())
                }.map { it.name }
            }
            if (dates.isEmpty()) missing = true
            for (metric in metrics) for (date in dates) {
                add(RecordQuery(design, intent, metric, date, today, weekStart))
            }
        }
    }
    return QueryOptions(choices, missing)
}

/** Re-bind to the current schema before decoding any row. No generic action or query language. */
internal fun RecordQuery.checkSource(actual: SavedDesign) {
    require(source == actual && this in recordQueries(listOf(actual), intent, today, weekStart).choices) {
        "The app or calculation changed. Ask again."
    }
}

internal fun RecordQuery.filters(): Record = buildMap {
    intent.category?.let { put("eq.category", it) }
    if (intent.measure == QuestionMeasure.UNPAID) {
        put("eq." + requireNotNull(source.definition.paymentField()), "unpaid")
    }
    dates?.let {
        val name = requireNotNull(dateField)
        put("from." + name, it.start.toString())
        put("to." + name, it.endInclusive.toString())
    }
}

internal fun RecordQuery.aggregate(entries: List<Record>): Aggregate {
    require(intent.measure.reportPeriod == null) { "Use the database for grouped reports." }
    val design = source.definition
    val rows = validateRecords(design.fields, entries)
    design.form?.let { validateFormRows(it, rows) }
    val matches = filterRecords(design.fields, rows, filters())
    return Aggregate(matches.size, if (matches.isEmpty()) null else metricValue(metric, matches))
}
