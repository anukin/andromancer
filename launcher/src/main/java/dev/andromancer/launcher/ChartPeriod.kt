package dev.andromancer.launcher

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** A read-only slice of a saved chart. It never changes the app's definition or grants. */
internal data class ChartPeriod(
    val field: String, val first: LocalDate, val last: LocalDate, val rollingDays: Boolean = false,
) {
    init {
        require(first.year in 1..9999 && last.year in 1..9999) { "Choose dates between years 0001 and 9999." }
        require(first <= last) { "The end date must be on or after the start date." }
    }

    val label get() = "$first to $last"
    val wholeMonths get() = first.dayOfMonth == 1 && last.dayOfMonth == last.lengthOfMonth()

    fun previous(): ChartPeriod {
        val start = if (wholeMonths && !rollingDays) {
            val months = ChronoUnit.MONTHS.between(YearMonth.from(first), YearMonth.from(last)) + 1
            first.minusMonths(months)
        } else first.minusDays(ChronoUnit.DAYS.between(first, last) + 1)
        require(start.year > 0) { "Choose a later or shorter range to include a previous period." }
        return ChartPeriod(field, start, first.minusDays(1), rollingDays)
    }

    fun checkSource(spec: LinkedSpec, chart: LinkedChart) {
        require(chart in spec.charts) { "Choose a saved chart from this app." }
        require(spec.fieldsAt(chart.level).any { it.name == field && it.type == ArgumentType.DATE }) {
            "Choose a date on the chart’s source screen."
        }
    }

    // DATE columns have already passed RecordField.normalize. The ISO order is chronological.
    private val lower = first.toString()
    private val upper = last.toString()
    fun includes(row: Record) = row.getValue(field) in lower..upper

    companion object {
        fun last30Days(field: String, today: LocalDate) =
            ChartPeriod(field, today.minusDays(29), today, rollingDays = true)

        fun parse(field: String, start: String, end: String): ChartPeriod {
            fun day(name: String, text: String) =
                LocalDate.parse(RecordField(name, ArgumentType.DATE).normalize(text.trim()))
            return ChartPeriod(field, day("start date", start), day("end date", end))
        }

        fun fullMonths(field: String, today: LocalDate, months: Int): ChartPeriod {
            require(months > 0)
            val boundary = today.withDayOfMonth(1)
            return ChartPeriod(field, boundary.minusMonths(months.toLong()), boundary.minusDays(1))
        }
    }
}

internal data class ChartComparison(val selected: ChartResult, val previous: ChartResult) {
    // Report the difference between the two numbers the owner actually sees.
    // An empty average has no value. A zero or negative base has no useful growth percentage.
    fun change(): String {
        if (selected.count == 0 && previous.count == 0) return "No matching records in either period"
        val current = selected.total.toBigDecimalOrNull()
        val baseline = previous.total.toBigDecimalOrNull()
        if (current == null || baseline == null) return "Both periods need records to compare this measure"
        val diff = current.subtract(baseline)
        if (diff.signum() == 0) return "No change"
        val direction = if (diff.signum() > 0) "Up" else "Down"
        val amount = diff.abs().toPlainString()
        if (baseline.signum() <= 0) return "$direction $amount"
        val percent = diff.abs().movePointRight(2).divide(baseline, 1, RoundingMode.HALF_UP)
        return if (percent < BigDecimal("0.1")) "$direction $amount (less than 0.1%)"
        else "$direction $amount (${percent.toPlainString()}%)"
    }
}
