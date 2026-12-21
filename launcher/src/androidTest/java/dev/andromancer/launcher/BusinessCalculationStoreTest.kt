package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class BusinessCalculationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Build a business app called Cedar. Track customers and jobs. "
    private val owner = mapOf("name" to "Example")
    private val job = mapOf("description" to "Installation", "date" to "2028-02-29", "status" to "completed")

    private fun design(terms: String): Definition {
        val tool = BusinessBuilder(request + terms)
        return requireNotNull(tool.draft?.design) { tool.issue ?: "Missing draft" }
    }

    @Test fun quoteInvoiceChartAndBackupAgreeToTheCentWithoutCarryingPermission() {
        val design = design("Total = hours * rate + parts. Automatically create invoices. Show weekly earnings.")
        val checks = probeBusiness(context, design).checks
        assertTrue("Paused and enabled invoice automation checked" in checks)
        assertTrue("Sample dashboard charts checked" in checks)
        val values = job + mapOf("hours" to "1.25", "rate" to "30.50", "parts" to "5")
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(design), null, null, owner)
            val id = db.linkedPage(app, null, 0).rows.single().id
            assertNull(db.previewAutomation(app, id, null, values).detail)
            db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db)
            app = db.get(app.id)
            val review = db.previewAutomation(app, id, null, values)
            assertEquals("43.13", review.detail?.get("amount"))
            assertEquals(0, db.linkedPage(app, id, 0).count)
            app = db.applyAutomation(review)
            assertEquals("43.13", db.linkedPage(app, id, 0).total)
            assertEquals("43.13", db.invoiceLedgers(app).single().balance.due)
            assertEquals("43.13", db.chartResult(app, design.linked!!.charts.single()).total)
            val archive = db.exportArchive()
            AppStore(context, null).use { restored ->
                restored.restoreArchive(archive)
                val reopened = restored.all().single()
                assertFalse(restored.automationAccess(reopened).allowed)
                assertEquals(design, reopened.definition)
                assertEquals("43.13", restored.invoiceLedgers(reopened).single().balance.due)
            }
        }
    }

    @Test fun customRuleRecomputesEitherInputAndKeepsUnrelatedEditsAtTheAgreedPrice() {
        val design = design("Total = (labor + parts) / 2. When completed, add 10% to the total every 2 matches.")
        assertTrue("Status and price adjustment checked" in probeBusiness(context, design).checks)
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(design), null, null, owner)
            val id = db.linkedPage(app, null, 0).rows.single().id
            val input = job + mapOf("labor" to "10.00", "parts" to "5.01")
            val first = db.previewLinkedRule(app, id, null, null, input)
            assertEquals("7.51", first.proposed)
            app = db.putLinked(app, id, null, input + ("net" to first.proposed))
            val second = db.previewLinkedRule(app, id, null, null, input)
            assertTrue(second.applied)
            assertEquals("8.26", second.proposed)
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinked(app, id, null, input + ("net" to "7.51"))
            }
            app = db.putLinked(app, id, null, input + ("net" to second.proposed))
            assertEquals("15.77", db.linkedPage(app, id, 0).total)
            val edit = linkedEditRequest(design.linked!!,
                "For Jobs when status is completed add 1 to labor + parts into net")
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, edit))
            val row = db.linkedPage(app, id, 0).rows.last()
            val retained = db.previewLinkedRule(app, id, null, row, input + ("description" to "Correction"))
            assertTrue(retained.retained)
            assertEquals("8.26", retained.proposed)
            for (field in listOf("labor", "parts")) {
                val changed = db.previewLinkedRule(app, id, null, row, input + (field to "12.00"))
                assertFalse(changed.retained)
                assertEquals(if (field == "labor") "18.01" else "23.00", changed.proposed)
            }
            val archive = db.exportArchive()
            assertTrue("\"version\":13" in archive.decodeToString())
            assertThrows(IllegalArgumentException::class.java) {
                decodeArchive(archive.decodeToString().replaceFirst("\"version\":13", "\"version\":12").encodeToByteArray())
            }
            AppStore(context, null).use { restored ->
                restored.restoreArchive(archive)
                val reopened = restored.all().single()
                val copied = restored.linkedPage(reopened, null, 0).rows.single().id
                assertEquals(app.definition, reopened.definition)
                assertEquals("15.77", restored.linkedPage(reopened, copied, 0).total)
            }
        }
    }

    @Test fun unrelatedCorrectionNeverRunsANewDivisionRuleOnAnOldZero() {
        val design = design("Total = labor + parts. When completed, add 1 to the total.")
        val input = job + mapOf("labor" to "12.00", "parts" to "0.00")
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(design), null, null, owner)
            val id = db.linkedPage(app, null, 0).rows.single().id
            app = db.putLinked(app, id, null, input + ("net" to "13.00"))
            val edit = linkedEditRequest(design.linked!!,
                "For Jobs when status is completed add 1 to labor / parts into net")
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app, edit))
            val row = db.linkedPage(app, id, 0).rows.single()
            val correction = input + ("description" to "New label")
            val saved = db.previewLinkedRule(app, id, null, row, correction)
            assertTrue(saved.retained)
            assertEquals("13.00", saved.proposed)
            app = db.putLinked(app, id, row, correction + ("net" to saved.proposed))
            val current = db.linkedPage(app, id, 0).rows.single()
            assertEquals("New label", current.values["description"])
            assertThrows(IllegalArgumentException::class.java) {
                db.previewLinkedRule(app, id, null, current, correction + ("labor" to "13.00"))
            }
            assertEquals("13.00", db.linkedPage(app, id, 0).total)
        }
    }

    @Test fun zeroDivisorFailsWithoutSavingOrChangingAnEarlierRow() {
        val design = design("Use formula labor / shares.")
        AppStore(context, null).use { db ->
            var app = db.putLinked(db.create(design), null, null, owner)
            val id = db.linkedPage(app, null, 0).rows.single().id
            val amount = job + mapOf("labor" to "10", "shares" to "3")
            val invalid = amount + ("shares" to "0")
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(app, id, null, invalid) }
            assertEquals(0, db.linkedPage(app, id, 0).count)
            app = db.putLinked(app, id, null, amount)
            val row = db.linkedPage(app, id, 0).rows.single()
            val original = db.exportArchive()
            assertThrows(IllegalArgumentException::class.java) { db.putLinked(app, id, row, invalid) }
            assertArrayEquals(original, db.exportArchive())
            assertEquals("3.33", db.linkedPage(app, id, 0).total)
        }
    }
}
