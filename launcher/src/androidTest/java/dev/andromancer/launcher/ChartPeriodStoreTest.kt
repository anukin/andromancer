package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ChartPeriodStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val visits = LinkedChart("Visits", LinkedLevel.CHILDREN, ChartMetric.SUM, "amount",
        ChartGroup.FIELD, "service", RuleCondition("status", RuleComparison.EQ, "completed"))
    private val invoices = LinkedChart("Invoices", LinkedLevel.DETAILS, ChartMetric.COUNT,
        group = ChartGroup.ALL)
    private val spec = LinkedSpec("Clients", listOf(RecordField("name", ArgumentType.TEXT)), "Visits",
        listOf(RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
            RecordField("day", ArgumentType.DATE), RecordField("booked", ArgumentType.DATE),
            RecordField("amount", ArgumentType.DECIMAL)),
        details = LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
            RecordField("day", ArgumentType.DATE), RecordField("amount", ArgumentType.DECIMAL))),
        charts = listOf(visits, invoices))

    private fun period(field: String, first: String, last: String) =
        ChartPeriod(field, LocalDate.parse(first), LocalDate.parse(last))

    private fun AppStore.fixture(): SavedApp {
        val design = linkedDefinition("Studio", spec)
        val created = create(design)
        val rows = List(30) { i -> mapOf("service" to if (i == 29) "Outside" else "Inside",
            "status" to if (i == 28) "cancelled" else "completed",
            "day" to when (i) { 0 -> "2028-01-01"; 1 -> "2028-03-31"; 29 -> "2028-04-01"; else -> "2028-02-29" },
            "booked" to if (i == 0) "2027-12-31" else "2028-04-01", "amount" to "1.00") }
        val details = List(30) { i -> listOf(mapOf("label" to "Invoice $i",
            "day" to if (i == 29) "2028-04-01" else "2028-03-31", "amount" to "1.00")) }
        transaction(true) {
            insertLinkedArchive(created.id, requireNotNull(design.linked), listOf(
                LinkedGroup(mapOf("name" to "Client"), rows, details)))
        }
        return get(created.id)
    }

    @Test fun inclusiveRangeUsesSelectedDateAndPreservesFilterAndSnapshot() {
        AppStore(context, null).use { db ->
            val app = db.fixture()
            val range = period("day", "2028-01-01", "2028-03-31")
            val result = db.chartResult(app, visits, range)
            val february = period("day", "2028-02-01", "2028-02-29")
            val comparison = db.chartComparison(app, visits, february)
            assertEquals(db.chartResult(app, visits, february), comparison.selected)
            assertEquals(db.chartResult(app, visits, february.previous()), comparison.previous)
            assertEquals("26.00", comparison.selected.total)
            assertEquals("1.00", comparison.previous.total)
            assertEquals("Up 25.00 (2500.0%)", comparison.change())
            assertEquals("28.00", result.total)
            assertEquals(28, result.count)
            assertEquals("Inside", result.buckets.single().label)
            val first = db.chartPage(app, visits, result.buckets.single().key, 0, range)
            val second = db.chartPage(app, visits, result.buckets.single().key, 25, range)
            assertEquals(28, first.count)
            assertEquals(25, first.rows.size)
            assertEquals(3, second.rows.size)
            assertTrue(first.rows.map { it.row.id }.intersect(second.rows.map { it.row.id }.toSet()).isEmpty())
            assertEquals(setOf("2028-01-01", "2028-02-29", "2028-03-31"),
                (first.rows + second.rows).map { it.row.values.getValue("day") }.toSet())
            assertEquals(0, db.chartResult(app, visits, period("booked", "2028-01-01", "2028-03-31")).count)
            assertEquals(29, db.chartResult(app, visits).count)
            assertEquals(app.recordVersion, db.get(app.id).recordVersion)
            val owner = db.linkedPage(app, null, 0).rows.single()
            val row = db.linkedPage(app, owner.id, 0).rows.first()
            db.putLinked(app, owner.id, row, row.values + ("amount" to "2.00"))
            assertThrows(IllegalArgumentException::class.java) { db.chartResult(app, visits, range) }
            assertThrows(IllegalArgumentException::class.java) { db.chartComparison(app, visits, range) }
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(app, visits, null, 0, range) }
        }
    }

    @Test fun detailRangeRetainsParentPathsAndPagesAndPdfUsesSameScope() {
        AppStore(context, null).use { db ->
            val app = db.fixture()
            val range = period("day", "2028-03-01", "2028-03-31")
            val result = db.chartResult(app, invoices, range)
            assertEquals(29, result.count)
            val first = db.chartPage(app, invoices, null, 0, range)
            val second = db.chartPage(app, invoices, null, 25, range)
            assertEquals(25, first.rows.size)
            assertEquals(4, second.rows.size)
            assertTrue((first.rows + second.rows).all { it.owner != null && it.root != null })
            assertTrue((first.rows + second.rows).none { it.row.values["label"] == "Invoice 29" })
            val reportRange = period("day", "2028-01-01", "2028-03-31")
            val report = BusinessPdfReview.prepare(db, app, BusinessDocument.ChartReport(0, reportRange)).content
            assertEquals("28.00", report.value)
            assertTrue(PdfLine("Inside", "28.00") in report.rows)
            assertFalse(report.rows.any { it.label == "Outside" })
            assertTrue(PdfLine("Day", "2028-01-01 to 2028-03-31") in report.rows)
        }
    }

    @Test fun invalidFieldAndUnsavedChartAreRejectedEvenForEmptyResults() {
        AppStore(context, null).use { db ->
            val app = db.create(linkedDefinition("Empty", spec))
            val bad = period("service", "2028-01-01", "2028-03-31")
            val missing = period("missing", "2028-01-01", "2028-03-31")
            for (range in listOf(bad, missing)) {
                assertThrows(IllegalArgumentException::class.java) { db.chartResult(app, visits, range) }
                assertThrows(IllegalArgumentException::class.java) { db.chartPage(app, visits, null, 0, range) }
            }
            val draft = visits.copy(name = "Draft")
            val valid = period("day", "2028-01-01", "2028-03-31")
            assertThrows(IllegalArgumentException::class.java) { db.chartResult(app, draft, valid) }
            assertThrows(IllegalArgumentException::class.java) { db.chartComparison(app, draft, valid) }
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(app, draft, null, 0, valid) }
        }
    }

    @Test fun previousPeriodKeepsWholeMonthsOrEqualConsecutiveDays() {
        assertEquals(period("day", "2027-10-01", "2027-12-31"),
            period("day", "2028-01-01", "2028-03-31").previous())
        assertEquals(period("day", "2028-01-01", "2028-01-31"),
            period("day", "2028-02-01", "2028-02-29").previous())
        assertEquals(period("day", "2028-02-26", "2028-02-28"),
            period("day", "2028-02-29", "2028-03-02").previous())
    }
}
