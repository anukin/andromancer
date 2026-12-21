package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class ChartWeekStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val spec = LinkedSpec("Customers", listOf(RecordField("name", ArgumentType.TEXT)), "Orders",
        listOf(RecordField("label", ArgumentType.TEXT), RecordField("date", ArgumentType.DATE),
            RecordField("status", ArgumentType.TEXT), RecordField("quantity", ArgumentType.DECIMAL),
            RecordField("price", ArgumentType.DECIMAL)), "quantity * price",
        LinkedDetails("Invoices", listOf(RecordField("label", ArgumentType.TEXT),
            RecordField("date", ArgumentType.DATE), RecordField("amount", ArgumentType.DECIMAL)), "amount * 2"))

    private fun order(label: String, day: String, quantity: String, price: String, status: String = "completed") =
        mapOf("label" to label, "date" to day, "status" to status, "quantity" to quantity, "price" to price)

    private fun invoice(label: String, day: String, amount: String) =
        mapOf("label" to label, "date" to day, "amount" to amount)

    private fun AppStore.saveChart(command: String): SavedApp {
        val definition = linkedDefinition("Sales", spec).editedLinkedDesign(requireNotNull(spec.chartRequest(command)))
        val created = create(definition)
        val groups = listOf(LinkedGroup(mapOf("name" to "Aster Example"),
            listOf(order("January Monday", "2025-01-06", "3.00", "10.00"),
                order("January Sunday", "2025-01-05", "0.35", "0.30"),
                order("December Monday", "2024-12-30", "0.35", "0.30"),
                order("December Sunday", "2024-12-29", "1.00", "1.00"),
                order("Draft", "2025-01-01", "99.00", "1.00", "draft")),
            details = listOf(listOf(invoice("January invoice", "2025-01-05", "1.25")), emptyList(),
                listOf(invoice("December invoice", "2024-12-30", "0.50")), emptyList(), emptyList())))
        transaction(true) { insertLinkedArchive(created.id, requireNotNull(definition.linked), groups) }
        return get(created.id)
    }

    @Test fun mondayBucketsSpanYearsAndDrillUsesTheSameFilteredRowsAsTheRoundedSum() {
        AppStore(context, null).use { db ->
            val app = db.saveChart("Chart Sales as sum Orders.@total by week date where status is completed")
            val chart = requireNotNull(app.definition.linked).charts.single()
            val result = db.chartResult(app, chart)
            assertEquals("31.22", result.total)
            assertEquals(4, result.count)
            assertEquals(listOf(
                ChartBucket("2024-12-23", "Week of 2024-12-23", "1.00", 1),
                ChartBucket("2024-12-30", "Week of 2024-12-30", "0.22", 2),
                ChartBucket("2025-01-06", "Week of 2025-01-06", "30.00", 1),
            ), result.buckets)
            val week = db.chartPage(app, chart, "2024-12-30", 0)
            assertEquals(2, week.count)
            assertEquals(setOf("January Sunday", "December Monday"), week.rows.map { it.row.values["label"] }.toSet())
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(app, chart, "2025-01-05", 0) }
        }
    }

    @Test fun exactDateGroupsAreChronologicalEvenWhenMeasurementsWouldSortDifferently() {
        AppStore(context, null).use { db ->
            val app = db.saveChart("Chart Dates as sum Orders.price by date where status is completed")
            val chart = requireNotNull(app.definition.linked).charts.single()
            val result = db.chartResult(app, chart)
            assertEquals(listOf("2024-12-29", "2024-12-30", "2025-01-05", "2025-01-06"), result.buckets.map { it.key })
            assertEquals(listOf("1.00", "0.30", "0.30", "10.00"), result.buckets.map { it.value })
        }
    }

    @Test fun invoiceChartsUseTheCurrentDetailFormulaAndReturnBothAncestors() {
        AppStore(context, null).use { db ->
            val app = db.saveChart("Chart Invoices as sum Invoices.@total by week date")
            val chart = requireNotNull(app.definition.linked).charts.single()
            val bucket = db.chartResult(app, chart).buckets.single()
            assertEquals(ChartBucket("2024-12-30", "Week of 2024-12-30", "3.50", 2), bucket)
            val rows = db.chartPage(app, chart, bucket.key, 0).rows
            assertEquals(mapOf("January invoice" to "January Monday", "December invoice" to "December Monday"),
                rows.associate { it.row.values["label"] to it.owner?.values?.get("label") })
            assertEquals(setOf("Aster Example"), rows.map { it.root?.values?.get("name") }.toSet())
            val changed = db.applyLinkedEdit(db.reviewLinkedEdit(app, LinkedEdit.Formula("amount * 3", LinkedLevel.DETAILS)))
            assertEquals("5.25", db.chartResult(changed, chart).total)
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(app, chart, bucket.key, 0) }
        }
    }
}
