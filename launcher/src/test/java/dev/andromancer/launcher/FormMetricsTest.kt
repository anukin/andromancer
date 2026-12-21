package dev.andromancer.launcher

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FormMetricsTest {
    private val fields = listOf(
        RecordField("item", ArgumentType.TEXT),
        RecordField("day", ArgumentType.DATE),
        RecordField("x", ArgumentType.DECIMAL),
        RecordField("y", ArgumentType.DECIMAL),
        RecordField("z", ArgumentType.DECIMAL),
    )
    private val today = LocalDate.of(2024, 3, 1)

    private fun value(op: String, rows: List<Record>, vararg args: String): String {
        val metric = Metric("Result", op, args.toList())
        validateMetric(metric, fields)
        return metricValue(metric, rows, today)
    }

    private fun rejects(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { block() }

    @Test fun validationRejectsUnknownOperationsAndUnusableFieldsBeforeDataEntry() {
        for (label in listOf("", " ", " padded", "two\nlines", "a".repeat(49))) {
            rejects { validateMetric(Metric(label, "count", emptyList()), fields) }
        }
        rejects { value("run", emptyList(), "x") }
        rejects { value("count", emptyList(), "item") }
        rejects { value("sum", emptyList(), "unknown") }
        rejects { value("sum", emptyList(), "item") }
        rejects { value("forecast", emptyList(), "x") }
        rejects { value("product", emptyList(), "x") }
        rejects { value("interest", emptyList(), "x", "day", "z") }
        rejects { value("payment", emptyList(), "x", "y", "z", "x") }
        rejects { validateMetric(Metric("Total", "sum", listOf("x")), fields + fields[2]) }
        assertEquals("0", value("count", emptyList()))
        assertEquals("0.00", value("sum", emptyList(), "x"))
        assertEquals("0.00", value("product", emptyList(), "x", "y"))
        assertEquals("No entries", value("remaining", emptyList(), "x", "y"))
    }

    @Test fun amountsUseExactDecimalsAndTheLatestBudget() {
        val first = listOf(mapOf("x" to "100", "y" to "12.50"), mapOf("x" to "100", "y" to "3.25"))
        val changed = first + listOf(mapOf("x" to "10", "y" to "1"))
        assertEquals("2", value("count", first))
        assertEquals("15.75", value("sum", first, "y"))
        assertEquals("84.25", value("remaining", first, "x", "y"))
        assertEquals("-6.75", value("remaining", changed, "x", "y"))
    }

    @Test fun productsPairEachRowsValuesAndRoundOnlyTheFinalTotal() {
        val rows = listOf(mapOf("x" to "2", "y" to "12.50"), mapOf("x" to "3", "y" to "3.25"))
        assertEquals("34.75", value("product", rows, "x", "y"))
        val tiny = mapOf("x" to "0.1", "y" to "0.05")
        assertEquals("0.01", value("product", listOf(tiny), "x", "y"))
        assertEquals("0.01", value("product", listOf(tiny, tiny), "x", "y"))
        val large = List(MAX_ITEMS) { mapOf("x" to "999999999.99", "y" to "2") }
        assertEquals("199999999998.00", value("product", large, "x", "y"))
    }

    @Test fun calculationsRejectInvalidNumbersDatesMissingInputsAndOversizeCollections() {
        rejects { value("sum", listOf(emptyMap()), "x") }
        rejects { value("count", List(MAX_ITEMS + 1) { emptyMap() }) }
        for (x in listOf("1e100000", "NaN", "-0.01", "1000000000", "0.001")) {
            rejects { value("sum", listOf(mapOf("x" to x)), "x") }
        }
        for (day in listOf("2026-02-31", "2026-2-01", "0000-01-01")) {
            rejects { value("forecast", days(day), "day") }
        }
    }

    private fun days(vararg values: String) = values.map { mapOf("day" to it) }

    @Test fun dateIntervalsUseDistinctSortedDatesAndPredictFromTheLastOne() {
        val dates = days("2026-02-28", "2026-01-01", "2026-01-29", "2026-01-29")
        assertEquals("29", value("meanDays", dates, "day"))
        assertEquals("2026-03-29", value("forecast", dates, "day"))
        val half = days("2024-02-01", "2024-02-29", "2024-03-29")
        assertEquals("29", value("meanDays", half, "day"))
        assertEquals("2024-04-27", value("forecast", half, "day"))
        for (op in listOf("meanDays", "forecast")) {
            assertEquals("Need two dates", value(op, emptyList(), "day"))
            assertEquals("Need two dates", value(op, dates.takeLast(2), "day"))
        }
        assertEquals("Out of range", value("forecast", days("9999-12-30", "9999-12-31"), "day"))
    }

    @Test fun streakEndsTodayAndStopsAtTheFirstGap() {
        val dates = days("2024-02-29", "2024-02-28", "2024-02-26", "2024-02-28", "2024-03-02")
        assertEquals("0", value("streak", emptyList(), "day"))
        assertEquals("0", value("streak", dates, "day"))
        assertEquals("3", value("streak", dates + days("2024-03-01"), "day"))
    }

    private fun inputs(x: String, y: String, z: String) = mapOf("x" to x, "y" to y, "z" to z)

    @Test fun loanCalculationsUseLatestInputsAndUnroundedInstallments() {
        val rows = listOf(inputs("1200", "12", "12.00"))
        assertEquals("106.62", value("payment", rows, "x", "y", "z"))
        assertEquals("79.42", value("interest", rows, "x", "y", "z"))
        val zero = rows + listOf(inputs("100", "0.00", "3"))
        assertEquals("33.33", value("payment", zero, "x", "y", "z"))
        assertEquals("0.00", value("interest", zero, "x", "y", "z"))
        assertEquals("833333.33", value("payment", listOf(inputs("999999999.99", "0", "1200")), "x", "y", "z"))
    }

    @Test fun invalidTermsCannotHideBehindANewerValidRow() {
        val valid = inputs("1200", "0", "12")
        val invalid = listOf(
            inputs("0", "10", "12"), inputs("1", "-1", "12"), inputs("1", "1", "0"),
            inputs("1", "1", "0.5"), inputs("1", "1", "1199.99"), inputs("1", "1", "1201")
        )
        for (op in listOf("payment", "interest")) {
            assertEquals("No entries", value(op, emptyList(), "x", "y", "z"))
            for (row in invalid) {
                rejects { value(op, listOf(row, valid), "x", "y", "z") }
                rejects { value(op, listOf(valid, row), "x", "y", "z") }
            }
        }
    }
}
