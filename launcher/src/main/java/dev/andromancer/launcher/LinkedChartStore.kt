package dev.andromancer.launcher

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

private const val CHART_CHANGED = "The linked app or its records changed. Reopen the chart."

internal fun AppStore.chartResult(app: SavedApp, chart: LinkedChart, period: ChartPeriod? = null): ChartResult =
    forDesign(app.design(), false) {
        val spec = chartSource(app)
        val query = chart.checked(spec)
        val results = ChartAccumulator(spec, query)
        scanChart(app.id, spec, query, period, withPath = false, accept = results::add)
        results.finish()
    }

internal fun AppStore.chartComparison(app: SavedApp, chart: LinkedChart, period: ChartPeriod): ChartComparison =
    forDesign(app.design(), false) {
        val spec = chartSource(app)
        val query = chart.checked(spec)
        val previous = period.previous()
        val selected = ChartAccumulator(spec, query)
        val earlier = ChartAccumulator(spec, query)
        // The ranges abut, so one cursor covers both periods without double counting.
        scanChart(app.id, spec, query, period.copy(first = previous.first), withPath = false) { entry ->
            if (period.includes(entry.row.values)) selected.add(entry) else earlier.add(entry)
        }
        ChartComparison(selected.finish(), earlier.finish())
    }

private class ChartAccumulator(private val spec: LinkedSpec, private val query: LinkedChart) {
    private val calculation = if (query.field == CALCULATED_AMOUNT) {
        if (query.level == LinkedLevel.DETAILS) spec.detailSpec() else spec
    } else null
    private val total = ChartMeasure(query.metric)
    private val groups = mutableMapOf<ChartKey, ChartMeasure>()

    fun add(entry: ChartEntry) {
        val values = entry.row.values
        val value = if (calculation != null) requireNotNull(calculation.value(values)).toBigDecimal()
            else query.field?.let { values.getValue(it).toBigDecimal() }
        total.add(value)
        entry.bucket(spec, query)?.let { key -> groups.getOrPut(key) { ChartMeasure(query.metric) }.add(value) }
    }
    fun finish(): ChartResult {
        val dateFieldGrouping = query.group == ChartGroup.FIELD &&
            spec.fieldsAt(query.level).any { it.name == query.groupField && it.type == ArgumentType.DATE }
        val ordered = if (query.group.isPeriod || dateFieldGrouping) groups.entries.sortedBy { it.key.key }
        else groups.entries.sortedWith { first, second ->
            val rank = second.value.compare(first.value)
            if (rank != 0) rank else compareValuesBy(first.key, second.key, ChartKey::label, ChartKey::key)
        }
        return ChartResult(total.display(), total.count, ordered.map { (key, group) ->
            ChartBucket(key.key, key.label, group.display(), group.count)
        })
    }
}

internal fun AppStore.chartPage(
    app: SavedApp, chart: LinkedChart, key: String?, offset: Int, period: ChartPeriod? = null,
): ChartPage =
    forDesign(app.design(), false) {
        val spec = chartSource(app)
        require(chart in spec.charts) { "Choose a saved chart from this app." }
        val query = chart.checked(spec)
        require(offset in 0..query.rowLimit && offset % LINKED_PAGE_SIZE == 0) { "Check the page number." }
        var count = 0
        val rows = buildList {
            scanChart(app.id, spec, query, period, withPath = true) { entry ->
                if (key == null || entry.bucket(spec, query)?.key == key) {
                    if (count >= offset && size < LINKED_PAGE_SIZE) add(ChartRecord(entry.row, entry.owner, entry.root))
                    count++
                }
            }
        }
        require(key == null || count > 0) { "This group is unavailable. Reopen the chart." }
        ChartPage(rows, count)
    }

private fun SQLiteDatabase.chartSource(app: SavedApp): LinkedSpec {
    val spec = requireNotNull(app.definition.linked) { "Choose a linked app." }
    require(recordVersion(app.id) == app.recordVersion) { CHART_CHANGED }
    return spec
}

private data class ChartKey(val key: String, val label: String)

private data class ChartEntry(val row: LinkedRow, val owner: LinkedRow?, val root: LinkedRow?, val reference: LinkedRow?) {
    fun bucket(spec: LinkedSpec, chart: LinkedChart): ChartKey? = when (chart.group) {
        ChartGroup.ALL -> null
        ChartGroup.FIELD -> row.values.getValue(requireNotNull(chart.groupField)).let { ChartKey(it, it) }
        ChartGroup.WEEK -> {
            val day = LocalDate.parse(row.values.getValue(requireNotNull(chart.groupField)))
            val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString()
            ChartKey(monday, "Week of $monday")
        }
        ChartGroup.MONTH -> row.values.getValue(requireNotNull(chart.groupField)).take(7).let { ChartKey(it, it) }
        ChartGroup.OWNER -> requireNotNull(owner).chartKey(spec.fieldsAt(chart.level.ownerLevel))
        ChartGroup.ROOT -> requireNotNull(root).chartKey(spec.parentFields)
        ChartGroup.REFERENCE -> reference?.chartKey(spec.parentFields) ?: ChartKey("unlinked", "Unlinked")
    }
}

private fun LinkedRow.chartKey(fields: List<RecordField>) = ChartKey(id.toString(), referenceName(fields))

private val LinkedLevel.ownerLevel get() = if (this == LinkedLevel.DETAILS) LinkedLevel.CHILDREN else LinkedLevel.PARENTS

private val LinkedChart.rowLimit get() = when (level) {
    LinkedLevel.PARENTS -> MAX_LINKED_PARENTS
    LinkedLevel.CHILDREN -> MAX_LINKED_CHILDREN
    LinkedLevel.DETAILS -> MAX_LINKED_DETAILS
}

/** The source row determines the grain. Each joined path or reference has at most one match. */
private fun SQLiteDatabase.scanChart(
    appId: Long, spec: LinkedSpec, chart: LinkedChart, period: ChartPeriod?, withPath: Boolean, accept: (ChartEntry) -> Unit,
) {
    period?.checkSource(spec, chart)
    val owner = if (chart.level != LinkedLevel.PARENTS && (withPath || chart.group == ChartGroup.OWNER))
        "owner.id,owner.payload" else "NULL,NULL"
    val root = if (chart.level == LinkedLevel.DETAILS && (withPath || chart.group == ChartGroup.ROOT))
        "root.id,root.payload" else "NULL,NULL"
    val reference = chart.group == ChartGroup.REFERENCE
    val referral = if (reference) "target.id,target.payload" else "NULL,NULL"
    val from = when (chart.level) {
        LinkedLevel.PARENTS -> "FROM linked_rows r WHERE r.app_id=? AND r.parent_id IS NULL"
        LinkedLevel.CHILDREN -> {
            val connection = if (reference) """LEFT JOIN linked_references link ON link.app_id=r.app_id AND link.child_id=r.id
                LEFT JOIN linked_rows target ON target.app_id=link.app_id AND target.id=link.target_id AND target.parent_id IS NULL"""
            else ""
            """FROM linked_rows r
               JOIN linked_rows owner ON owner.app_id=r.app_id AND owner.id=r.parent_id AND owner.parent_id IS NULL
               $connection WHERE r.app_id=?"""
        }
        LinkedLevel.DETAILS -> """FROM linked_details r
            JOIN linked_rows owner ON owner.app_id=r.app_id AND owner.id=r.parent_id
            JOIN linked_rows root ON root.app_id=owner.app_id AND root.id=owner.parent_id AND root.parent_id IS NULL
            WHERE r.app_id=?"""
    }
    val fields = spec.fieldsAt(chart.level)
    val ownerFields = spec.fieldsAt(chart.level.ownerLevel)
    val limit = chart.rowLimit
    rawQuery("SELECT r.id,r.payload,$owner,$root,$referral $from ORDER BY r.id LIMIT ?",
        arrayOf(appId.toString(), (limit + 1).toString())).use { cursor ->
        var scanned = 0
        while (cursor.moveToNext()) {
            check(++scanned <= limit)
            val row = requireNotNull(cursor.chartRow(0, fields))
            if (period != null && !period.includes(row.values)) continue
            if (chart.filter?.matches(fields, row.values) == false) continue
            accept(ChartEntry(row, cursor.chartRow(2, ownerFields), cursor.chartRow(4, spec.parentFields),
                cursor.chartRow(6, spec.parentFields)))
        }
    }
}

private fun Cursor.chartRow(column: Int, fields: List<RecordField>): LinkedRow? =
    if (isNull(column)) null else LinkedRow(getLong(column), decodeLinked(fields, getString(column + 1)))

private class ChartMeasure(private val metric: ChartMetric) {
    var count = 0
        private set
    private var amount: BigDecimal? = null

    fun add(value: BigDecimal?) {
        count++
        if (value != null) amount = when (metric) {
            ChartMetric.MIN -> amount?.min(value) ?: value
            ChartMetric.MAX -> amount?.max(value) ?: value
            else -> (amount ?: BigDecimal.ZERO).add(value)
        }
    }

    fun display(): String = when (metric) {
        ChartMetric.COUNT -> count.toString()
        ChartMetric.SUM -> money(amount ?: BigDecimal.ZERO)
        ChartMetric.AVERAGE -> amount?.divide(BigDecimal.valueOf(count.toLong()), 2, RoundingMode.HALF_UP)?.toPlainString() ?: "—"
        ChartMetric.MIN, ChartMetric.MAX -> amount?.let(::money) ?: "—"
    }

    // Compare nonempty averages as ratios so distinct measurements do not tie after display rounding.
    fun compare(other: ChartMeasure): Int = when (metric) {
        ChartMetric.COUNT -> count.compareTo(other.count)
        ChartMetric.AVERAGE -> requireNotNull(amount).multiply(BigDecimal.valueOf(other.count.toLong())).compareTo(
            requireNotNull(other.amount).multiply(BigDecimal.valueOf(count.toLong())))
        else -> requireNotNull(amount).compareTo(requireNotNull(other.amount))
    }

    private fun money(value: BigDecimal) = value.setScale(2, RoundingMode.HALF_UP).toPlainString()
}
