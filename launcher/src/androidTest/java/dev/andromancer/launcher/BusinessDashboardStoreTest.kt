package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BusinessDashboardStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun archiveRestoresWeekMembershipNetAndDetailsWithoutRejoiningEveryInvoice() {
        val request = "Create a business app. Track clients and visits with quantity and price. Keep invoices. " +
            "Give 10% off every second visit. Show weekly earnings and weekly invoices."
        val design = requireNotNull(BusinessBuilder(request).draft?.design)
        val (work, invoices) = design.linked!!.charts
        val archive = AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(design), null, null, mapOf("name" to "Poppy Example"))
            val owner = db.linkedPage(app, null, 0).rows.single()
            for ((i, status) in listOf("completed", "scheduled", "completed").withIndex()) {
                val values = mapOf("description" to "Visit $i", "quantity" to "2", "price" to "35",
                    "date" to "2028-05-0${i + 1}", "status" to status, "net" to if (i == 2) "63.00" else "70.00")
                app = db.putLinked(app, owner.id, null, values)
            }
            val visit = db.linkedPage(app, owner.id, 0).rows.single { it.values["description"] == "Visit 0" }
            for (amount in listOf("25", "45")) app = db.putLinkedDetail(app, owner.id, visit.id, null,
                mapOf("label" to "Part", "amount" to amount, "date" to "2028-05-10"))
            assertEquals("133.00", db.chartResult(app, work).total)
            val json = db.exportArchive().toString(Charsets.UTF_8)
            assertTrue(json.contains("\"version\":10"))
            val bad = json.replaceFirst("\"version\":10", "\"version\":9").toByteArray()
            assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad) }
            assertEquals(listOf(app), db.all())
            json.toByteArray()
        }
        AppStore(context, null).use { db ->
            db.restoreArchive(archive)
            val fresh = db.all().single()
            assertEquals(design.linked, fresh.definition.linked)
            assertEquals(ChartBucket("2028-05-01", "Week of 2028-05-01", "133.00", 2),
                db.chartResult(fresh, work).buckets.single())
            assertEquals(ChartBucket("2028-05-08", "Week of 2028-05-08", "70.00", 2),
                db.chartResult(fresh, invoices).buckets.single())
            val entries = db.chartPage(fresh, work, "2028-05-01", 0).rows
            assertEquals(listOf("Visit 0", "Visit 2"), entries.map { it.row.values["description"] })
            assertEquals(setOf("Poppy Example"), entries.map { it.owner!!.values["name"] }.toSet())
        }
    }
}
