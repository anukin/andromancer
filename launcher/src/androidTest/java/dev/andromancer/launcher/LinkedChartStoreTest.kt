package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedChartStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val parentFields = listOf(
        RecordField("name", ArgumentType.TEXT), RecordField("joined", ArgumentType.DATE),
        RecordField("credit", ArgumentType.DECIMAL),
    )
    private val visitFields = listOf(
        RecordField("service", ArgumentType.TEXT), RecordField("status", ArgumentType.TEXT),
        RecordField("day", ArgumentType.DATE), RecordField("amount", ArgumentType.DECIMAL),
    )
    private val detailFields = listOf(
        RecordField("label", ArgumentType.TEXT), RecordField("day", ArgumentType.DATE),
        RecordField("cost", ArgumentType.DECIMAL),
    )
    private val clientA = mapOf("name" to "Same name", "joined" to "2026-01-02", "credit" to "20.00")
    private val clientB = mapOf("name" to "Same name", "joined" to "2026-02-10", "credit" to "10.00")
    private val trimJan = visit("Trim", "completed", "2026-01-10", "1.00")
    private val trimFeb = visit("Trim", "completed", "2026-02-10", "1.01")
    private val colorFeb = visit("Color", "completed", "2026-02-12", "2.00")
    private val bookedFeb = visit("Color", "booked", "2026-02-20", "2.00")
    private val bill = mapOf("label" to "Bill", "day" to "2026-02-12", "cost" to "0.25")

    private fun visit(service: String, status: String, day: String, amount: String) =
        mapOf("service" to service, "status" to status, "day" to day, "amount" to amount)

    private fun spec(charts: List<LinkedChart> = emptyList(), reference: String? = "Related client") = LinkedSpec(
        "Clients", parentFields, "Visits", visitFields,
        details = LinkedDetails("Invoices", detailFields), reference = reference, charts = charts,
    )

    private fun app(db: AppStore, charts: List<LinkedChart> = emptyList()): SavedApp {
        val design = linkedDefinition("Studio", spec(charts))
        val created = db.create(design)
        db.transaction(true) {
            insertLinkedArchive(created.id, requireNotNull(design.linked), listOf(
                LinkedGroup(clientA, listOf(trimJan, trimFeb, colorFeb),
                    listOf(listOf(bill), emptyList(), emptyList()), references = listOf(2, 0, 2)),
                LinkedGroup(clientB, listOf(bookedFeb), listOf(emptyList()), references = listOf(1)),
            ))
        }
        return db.get(created.id)
    }

    private fun chart(
        metric: ChartMetric, level: LinkedLevel = LinkedLevel.CHILDREN, field: String? = null,
        group: ChartGroup = ChartGroup.ALL, groupField: String? = null, filter: RuleCondition? = null,
        name: String = "Visits",
    ) = LinkedChart(name, level, metric, field, group, groupField, filter)

    @Test fun countSumWeightedAverageHalfUpMinMaxAndFilteredEmptyResultsUseTheSameRows() {
        AppStore(context, null).use { db ->
            val saved = app(db)
            val completed = RuleCondition("status", RuleComparison.EQ, "completed")
            val count = db.chartResult(saved, chart(ChartMetric.COUNT, filter = completed))
            assertEquals("3", count.total)
            assertEquals(3, count.count)

            val sum = db.chartResult(saved, chart(ChartMetric.SUM, field = "amount", filter = completed))
            assertEquals("4.01", sum.total)
            assertEquals(3, sum.count)
            val average = db.chartResult(saved, chart(ChartMetric.AVERAGE, field = "amount",
                filter = RuleCondition("service", RuleComparison.EQ, "Trim")))
            assertEquals("1.01", average.total) // (1.00 + 1.01) / 2 = 1.005, rounded half up
            assertEquals(2, average.count)
            val service = db.chartResult(saved, chart(ChartMetric.AVERAGE, field = "amount",
                group = ChartGroup.FIELD, groupField = "service", filter = completed))
            assertEquals("1.34", service.total)
            assertEquals(listOf("2.00", "1.01"), service.buckets.map { it.value })
            val minimum = db.chartResult(saved, chart(ChartMetric.MIN, field = "amount", filter = completed))
            assertEquals("1.00", minimum.total)
            val maximum = db.chartResult(saved, chart(ChartMetric.MAX, field = "amount", filter = completed))
            assertEquals("2.00", maximum.total)

            val noMatches = RuleCondition("status", RuleComparison.EQ, "never")
            assertEquals("0", db.chartResult(saved, chart(ChartMetric.COUNT, filter = noMatches)).total)
            assertEquals("0.00", db.chartResult(saved,
                chart(ChartMetric.SUM, field = "amount", filter = noMatches)).total)
            for (metric in listOf(ChartMetric.AVERAGE, ChartMetric.MIN, ChartMetric.MAX)) {
                assertEquals("—", db.chartResult(saved, chart(metric, field = "amount", filter = noMatches)).total)
            }
            assertTrue(db.chartResult(saved, chart(ChartMetric.COUNT, filter = noMatches)).buckets.isEmpty())
        }
    }

    @Test fun ownerAndMonthGroupsKeepDuplicateNamesSeparateAndGroupDatesByMonth() {
        AppStore(context, null).use { db ->
            val ownerChart = chart(ChartMetric.COUNT, group = ChartGroup.OWNER)
            val monthChart = chart(ChartMetric.SUM, field = "amount", group = ChartGroup.MONTH,
                groupField = "day", filter = RuleCondition("status", RuleComparison.EQ, "completed"), name = "By month")
            val saved = app(db, listOf(ownerChart, monthChart))
            val parents = db.linkedPage(saved, null, 0).rows
            val owners = db.chartResult(saved, ownerChart)
            assertEquals(4, owners.count)
            assertEquals(2, owners.buckets.size)
            assertEquals(setOf(3, 1), owners.buckets.map { it.count }.toSet())
            assertTrue(owners.buckets.any { it.label.contains("#${parents[0].id}") })
            assertTrue(owners.buckets.any { it.label.contains("#${parents[1].id}") })
            val firstOwnerBucket = owners.buckets.single { it.label.contains("#${parents[0].id}") }
            val ownerPage = db.chartPage(saved, ownerChart, firstOwnerBucket.key, 0)
            assertEquals(firstOwnerBucket.count, ownerPage.count)
            assertTrue(ownerPage.rows.all { it.owner?.id == parents[0].id })

            val months = db.chartResult(saved, monthChart)
            assertEquals(2, months.buckets.size)
            assertEquals(3, months.buckets.sumOf { it.count })
            assertEquals(setOf("1.00", "3.01"), months.buckets.map { it.value }.toSet())
            for (bucket in months.buckets) {
                assertEquals(bucket.count, db.chartPage(saved, monthChart, bucket.key, 0).count)
            }

            val parentDates = db.chartResult(saved, chart(ChartMetric.COUNT, level = LinkedLevel.PARENTS,
                group = ChartGroup.MONTH, groupField = "joined"))
            assertEquals(2, parentDates.buckets.size)
            assertEquals(2, parentDates.count)
        }
    }

    @Test fun referenceGroupingSeparatesReferredAndUnlinkedChildren() {
        AppStore(context, null).use { db ->
            val referenceChart = chart(ChartMetric.COUNT, group = ChartGroup.REFERENCE)
            val saved = app(db, listOf(referenceChart))
            val parents = db.linkedPage(saved, null, 0).rows
            val result = db.chartResult(saved, referenceChart)
            assertEquals(4, result.count)
            assertEquals(4, result.buckets.sumOf { it.count })
            val unlinked = result.buckets.single { it.label == "Unlinked" }
            assertEquals(1, unlinked.count)
            assertTrue(result.buckets.any { it.label.contains("#${parents[0].id}") })
            assertTrue(result.buckets.any { it.label.contains("#${parents[1].id}") })
            for (bucket in result.buckets) {
                assertEquals(bucket.count, db.chartPage(saved, referenceChart, bucket.key, 0).count)
            }
        }
    }

    @Test fun chartPagesAreBoundedAndReturnOwnerAndRootIdentityForDetails() {
        AppStore(context, null).use { db ->
            val rows = List(30) { index -> visit("Service $index", "completed", "2026-03-01", "1.00") }
            val details = List(30) { listOf(bill) }
            val design = linkedDefinition("Paged", spec(listOf(
                chart(ChartMetric.COUNT), chart(ChartMetric.COUNT, level = LinkedLevel.DETAILS, name = "Invoices"),
            )))
            val created = db.create(design)
            db.transaction(true) {
                insertLinkedArchive(created.id, requireNotNull(design.linked), listOf(
                    LinkedGroup(clientA, rows, details, references = List(30) { 0 }),
                ))
            }
            val saved = db.get(created.id)
            val storedChart = requireNotNull(saved.definition.linked?.charts).first()
            val first = db.chartPage(saved, storedChart, null, 0)
            val next = db.chartPage(saved, storedChart, null, 25)
            assertEquals(30, first.count)
            assertEquals(25, first.rows.size)
            assertEquals(5, next.rows.size)
            assertTrue(first.rows.map { it.row.id }.intersect(next.rows.map { it.row.id }.toSet()).isEmpty())
            val chartDetails = requireNotNull(saved.definition.linked?.charts).last()
            val draft = db.chartResult(saved, chartDetails)
            assertEquals(30, draft.count)
            val detailPage = db.chartPage(saved, chartDetails, null, 0)
            assertEquals(25, detailPage.rows.size)
            assertTrue(detailPage.rows.all { it.owner != null && it.root != null })
            assertTrue(detailPage.rows.all { it.owner?.id != it.root?.id })
            assertEquals(30, db.chartResult(saved, storedChart).count)
        }
    }

    @Test fun draftCanBeSummarizedButCannotBeDrilledAndWritesInvalidateOldSnapshots() {
        AppStore(context, null).use { db ->
            val saved = app(db, listOf(chart(ChartMetric.COUNT)))
            val draft = chart(ChartMetric.SUM, field = "amount")
            assertEquals("6.01", db.chartResult(saved, draft).total)
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(saved, draft, null, 0) }

            val savedChart = requireNotNull(saved.definition.linked?.charts).single()
            val owner = db.linkedPage(saved, null, 0).rows.first().id
            val rows = db.linkedPage(saved, owner, 0).rows
            db.putLinked(saved, owner, rows.first(), rows.first().values + ("amount" to "3.00"))
            assertThrows(IllegalArgumentException::class.java) { db.chartResult(saved, savedChart) }
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(saved, savedChart, null, 0) }
        }
    }

    @Test fun chartQueriesStayWithinTheSelectedApp() {
        AppStore(context, null).use { db ->
            val first = app(db, listOf(chart(ChartMetric.SUM, field = "amount")))
            val secondDesign = linkedDefinition("Other", spec(listOf(chart(ChartMetric.SUM, field = "amount"))))
            val other = db.create(secondDesign)
            db.transaction(true) {
                insertLinkedArchive(other.id, requireNotNull(secondDesign.linked), listOf(
                    LinkedGroup(clientA, listOf(visit("Only", "completed", "2026-03-01", "99.00")),
                        details = listOf(emptyList()), references = listOf(0)),
                ))
            }
            val firstChart = requireNotNull(first.definition.linked?.charts).single()
            val second = db.get(other.id)
            val secondChart = requireNotNull(second.definition.linked?.charts).single()
            assertEquals("6.01", db.chartResult(first, firstChart).total)
            assertEquals("99.00", db.chartResult(second, secondChart).total)
            assertEquals(4, db.chartResult(first, firstChart).count)
            assertEquals(1, db.chartResult(second, secondChart).count)
        }
    }
}
