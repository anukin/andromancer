package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class GeneratedPricingStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val start = "Build a business app called Maple. Track clients and purchases with quantity and price. "
    private val invoice = "Create invoices automatically."

    private fun definition(more: String): Definition {
        val builder = BusinessBuilder(start + more)
        return requireNotNull(builder.draft) { builder.issue ?: "Expected a complete design" }.design
    }

    private fun AppStore.book(more: String): Pair<SavedApp, Long> {
        val app = putLinked(create(definition(more)), null, null, mapOf("name" to "Aster Example"))
        val id = linkedPage(app, null, 0).rows.single().id
        assertFalse(automationAccess(app).allowed)
        reviewAutomationAccess(app, automationAccess(app), true).save(this)
        return get(app.id) to id
    }

    private fun row(status: String = "completed", units: String = "3", unitPrice: String = "4.25") =
        mapOf("description" to "Paper", "date" to "2028-05-16", "status" to status,
            "quantity" to units, "price" to unitPrice)

    @Test fun fullCalculatedAmountFlowsThroughCreateAndUpdateAndSurvivesARestore() {
        AppStore(context, null).use { db ->
            val (start, owner) = db.book(invoice)
            val preview = db.previewAutomation(start, owner, null, row())
            assertEquals(mapOf("label" to "Paper", "date" to "2028-05-16", "amount" to "12.75"), preview.detail)
            assertEquals(LinkedCounts(1, 0, 0), db.get(start.id).linkedCounts)
            var app = db.applyAutomation(preview)
            assertThrows(IllegalArgumentException::class.java) { db.applyAutomation(preview) }
            app = db.applyAutomation(db.previewAutomation(app, owner, null, row("draft", "1.5", "1.25")))
            val pending = db.linkedPage(app, owner, 0).rows.single { it.values["status"] == "draft" }
            val change = db.previewAutomation(app, owner, pending, row(units = "1.5", unitPrice = "1.25"))
            assertEquals("1.88", change.detail?.get("amount"))
            app = db.applyAutomation(change)
            assertEquals(LinkedCounts(1, 2, 2), app.linkedCounts)
            assertEquals("14.63", db.linkedPage(app, owner, 0).total)
            val archive = db.exportArchive()
            val json = archive.toString(Charsets.UTF_8)
            assertTrue(json.contains("\"version\":9"))
            assertTrue(json.contains("@total"))
            assertFalse(json.contains("allowed"))
            assertThrows(IllegalArgumentException::class.java) {
                db.restoreArchive(json.replaceFirst("\"version\":9", "\"version\":8").toByteArray())
            }
            db.restoreArchive(archive)
            val copy = db.all().single { it.id != app.id }
            val newId = db.linkedPage(copy, null, 0).rows.single().id
            assertNotEquals(owner, newId)
            assertEquals("14.63", db.linkedPage(copy, newId, 0).total)
            assertEquals(AutomationAccess(0, false, 2), db.automationAccess(copy))
            assertTrue(db.automationAccess(app).allowed)
        }
    }

    @Test fun productDiscountIsBasedOnRoundedGrossAndRemainsBoundToBothFactors() {
        AppStore(context, null).use { db ->
            val (app, owner) = db.book("Apply 10% off every second purchase. $invoice")
            val original = db.applyAutomation(db.previewAutomation(app, owner, null, row() + ("net" to "12.75")))
            val input = row(units = "3", unitPrice = "0.05")
            val value = db.previewLinkedRule(original, owner, null, null, input)
            assertEquals("0.15", value.source)
            assertEquals("0.13", value.proposed)
            assertTrue(value.applied)
            val review = db.previewAutomation(original, owner, null, input + ("net" to value.proposed))
            assertEquals("0.13", review.detail?.get("amount"))
            val saved = db.applyAutomation(review)
            val before = db.linkedPage(saved, owner, 0).rows.single { it.values["net"] == "0.13" }
            val changed = db.previewLinkedRule(saved, owner, null, before, input + ("quantity" to "6"))
            assertFalse(changed.retained)
            assertEquals("0.27", changed.proposed)
            val priceChange = db.previewLinkedRule(saved, owner, null, before, input + ("price" to "0.10"))
            assertFalse(priceChange.retained)
            assertEquals("0.27", priceChange.proposed)
            val edited = db.previewLinkedRule(saved, owner, null, before, input + ("description" to "Card"))
            assertTrue(edited.retained)
            assertEquals(value.proposed, edited.proposed)
            assertThrows(IllegalArgumentException::class.java) {
                db.previewAutomation(saved, owner, before, input + ("quantity" to "6") + ("net" to "0.13"))
            }
            assertEquals(saved, db.get(saved.id))
            assertEquals("12.88", db.linkedPage(saved, owner, 0).total)
        }
    }

    @Test fun unsupportedInvoiceMagnitudeFailsBeforeEitherWrite() {
        AppStore(context, null).use { db ->
            val (app, owner) = db.book(invoice)
            val archive = db.exportArchive()
            assertThrows(IllegalArgumentException::class.java) {
                db.previewAutomation(app, owner, null, row(units = "999999999", unitPrice = "999999999"))
            }
            assertArrayEquals(archive, db.exportArchive())
        }
    }
}
