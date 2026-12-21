package dev.andromancer.launcher

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal data class Metric(val label: String, val op: String, val args: List<String>)

// Only named operators and typed field references are executable.
private fun Metric.inputs(): List<RecordField> {
    require(label.isDisplayText(48)) { "Use a metric label of 1 to 48 characters." }
    val types = FormCatalog.calculation(op).inputs
    require(args.size == types.size) { "Check the number of fields for $op." }
    return args.zip(types, ::RecordField)
}

internal fun validateMetric(metric: Metric, fields: List<RecordField>) {
    for (input in metric.inputs()) {
        require(fields.singleOrNull { it.name == input.name } == input) {
            "Check the field names and types for ${metric.op}."
        }
    }
}

private fun BigDecimal.displayAmount(): String = setScale(2, RoundingMode.HALF_UP).toPlainString()

/** Use record order for the latest inputs. A date series orders distinct calendar days itself. */
internal fun metricValue(
    metric: Metric, rows: List<Record>, today: LocalDate = LocalDate.now(), budget: String? = null,
): String {
    require(rows.size <= MAX_ITEMS) { "Too many records." }
    val inputs = metric.inputs()
    fun Record.value(index: Int): String {
        val field = inputs[index]
        return field.normalize(requireNotNull(get(field.name)) { "Missing calculation input." })
    }
    fun Record.number(index: Int) = BigDecimal(value(index))

    return when (metric.op) {
        "count" -> rows.size.toString()
        "sum" -> rows.sumOf { it.number(0) }.displayAmount()
        "product" -> rows.sumOf { it.number(0) * it.number(1) }.displayAmount()
        "remaining" -> {
            val limit = budget?.let { BigDecimal(inputs.first().normalize(it)) }
                ?: rows.lastOrNull()?.number(0) ?: return "No entries"
            (limit - rows.sumOf { it.number(1) }).displayAmount()
        }
        "meanDays", "forecast", "streak" -> {
            val days = rows.mapTo(sortedSetOf()) { LocalDate.parse(it.value(0)) }
            if (metric.op == "streak") {
                var streak = 0L
                while (today.minusDays(streak) in days) streak++
                return streak.toString()
            }
            if (days.size < 2) return "Need two dates"
            val intervals = days.size - 1
            val span = ChronoUnit.DAYS.between(days.first(), days.last())
            val average = (span + intervals / 2) / intervals
            if (metric.op == "meanDays") return average.toString()
            days.last().plusDays(average).takeIf { it.year <= 9999 }?.toString() ?: "Out of range"
        }
        "payment", "interest" -> {
            val latest = rows.lastOrNull() ?: return "No entries"
            // Check all terms so removing the latest record cannot expose an invalid calculation.
            for (row in rows) {
                require(row.number(0).signum() > 0) { "Enter a positive principal." }
                row.number(1)
                val term = row.number(2)
                require(term.stripTrailingZeros().scale() <= 0 && term.toInt() in 1..1200) {
                    "Enter a whole term of 1 to 1200 months."
                }
            }
            val principal = latest.number(0)
            val months = latest.number(2)
            val precision = MathContext.DECIMAL128
            val rate = latest.number(1).divide(BigDecimal(1200), precision)
            val payment = if (rate.signum() == 0) {
                principal.divide(months, precision)
            } else {
                val discount = (BigDecimal.ONE + rate).pow(-months.toInt(), precision)
                (principal * rate).divide(BigDecimal.ONE.subtract(discount, precision), precision)
            }
            // Interest is calculated before rounding the displayed monthly payment.
            (if (metric.op == "payment") payment else payment * months - principal).displayAmount()
        }
        else -> throw IllegalArgumentException("Unknown calculation.")
    }
}
