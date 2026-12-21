package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedChartArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val revenue = "Chart Revenue as sum Visits.net by service where status is completed"
    private val count = "Chart Attendance as count Visits by status"
    private val entry = mapOf("service" to "Cut", "status" to "completed", "fee" to "70.00", "net" to "63.00")

    private fun AppStore.request(app: SavedApp, command: String): SavedApp =
        applyLinkedEdit(reviewLinkedEdit(app, linkedEditRequest(requireNotNull(app.definition.linked), command)))

    @Test fun encryptedCopyKeepsOrderFiltersAndRenamesButRecalculatesUsingItsOwnRows() {
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(definition), null, null, mapOf("name" to "Lee Example"))
            val owner = db.linkedPage(app, null, 0).rows.single()
            app = db.putLinked(app, owner.id, null, entry)
            app = db.putLinked(app, owner.id, null, entry + ("status" to "cancelled"))
            val rowsVersion = app.recordVersion
            app = db.request(app, revenue)
            app = db.request(app, count)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, LinkedEdit.MoveChart(1, -1)))
            val table = requireNotNull(app.definition.linked).charts.first().copy(style = ChartStyle.TABLE)
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, LinkedEdit.Chart(0, table)))
            assertEquals(rowsVersion, app.recordVersion)
            app = db.request(app, "Rename net to finalfee in Visits")
            app = db.request(app, "Rename service to treatment in Visits")
            app = db.request(app, "Rename status to stage in Visits")
            val key = java.util.UUID.randomUUID().toString().toCharArray()
            try {
                val (encrypted, _) = db.encryptedSnapshot(key)
                RestoreReview.unlock(encrypted, key).restore(db)
            } finally { key.fill('\u0000') }
            var copy = db.all().single { it.id != app.id }
            assertEquals(db.history(app.id), db.history(copy.id))
            val charts = requireNotNull(copy.definition.linked).charts
            assertEquals(requireNotNull(app.definition.linked).charts, charts)
            val (attendance, fees) = charts
            assertEquals(table.copy(groupField = "stage"), attendance)
            assertEquals("finalfee", fees.field)
            assertEquals("treatment", fees.groupField)
            assertEquals("stage", fees.filter?.field)
            assertEquals("2", db.chartResult(copy, attendance).total)
            assertEquals("63.00", db.chartResult(copy, fees).total)
            val match = db.chartPage(copy, fees, "Cut", 0).rows.single()
            val copiedOwner = requireNotNull(match.owner)
            assertNotEquals(owner.id, copiedOwner.id)
            copy = db.putLinked(copy, copiedOwner.id, match.row, match.row.values + ("stage" to "cancelled"))
            assertEquals("0.00", db.chartResult(copy, fees).total)
            assertTrue(db.chartPage(copy, fees, null, 0).rows.isEmpty())
            assertEquals("63.00", db.chartResult(app, fees).total)
            assertEquals(owner, db.chartPage(app, fees, "Cut", 0).rows.single().owner)
        }
    }

    @Test fun removedChartsKeepVersionedHistoryAndTamperingCannotInstallAnyApps() {
        AppStore(context, null).use { db ->
            val saved = db.request(db.create(definition), revenue)
            val removed = db.request(saved, "Remove chart Revenue")
            assertTrue(requireNotNull(removed.definition.linked).charts.isEmpty())
            val json = db.exportArchive().toString(Charsets.UTF_8)
            assertTrue(json.contains("\"version\":7"))
            for (bad in listOf(json.replaceFirst("\"version\":7", "\"version\":6"),
                json.replaceFirst("|SUM|net|", "|SUM|status|"),
                json.replaceFirst("|BARS|", "|SCRIPT|"))) {
                assertNotEquals(json, bad)
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad.toByteArray()) }
                assertEquals(listOf(removed), db.all())
            }
            db.restoreArchive(json.toByteArray())
            val copy = db.all().single { it.id != removed.id }
            assertEquals(listOf(3, 2, 1), db.history(copy.id))
            assertTrue(requireNotNull(copy.definition.linked).charts.isEmpty())
            val chart = requireNotNull(saved.definition.linked).charts.single()
            assertThrows(IllegalArgumentException::class.java) { db.chartPage(copy, chart, null, 0) }
            assertThrows(IllegalArgumentException::class.java) { db.chartResult(saved, chart) }
        }
    }
}
