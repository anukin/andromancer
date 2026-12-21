package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedAutomationArchiveTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val action = "When Visits.status becomes completed create Invoices with label from service and amount from net"
    private val visit = mapOf("service" to "Cut", "status" to "completed", "fee" to "70.00", "net" to "70.00")

    private fun AppStore.change(app: SavedApp, command: String): SavedApp =
        applyLinkedEdit(reviewLinkedEdit(app, linkedEditRequest(requireNotNull(app.definition.linked), command)))

    private fun AppStore.enable(app: SavedApp) =
        reviewAutomationAccess(app, automationAccess(app), true).save(this)

    private fun AppStore.sample(): SavedApp {
        var app = change(create(base), action)
        repeat(2) { app = putLinked(app, null, null, mapOf("name" to "Same name")) }
        val (first, second) = linkedPage(app, null, 0).rows
        val off = exportArchive()
        enable(app)
        assertArrayEquals(off, exportArchive())
        // The receipt order is deliberately different from the parent order in the archive.
        app = applyAutomation(previewAutomation(app, second.id, null, visit + ("service" to "Colour")))
        app = applyAutomation(previewAutomation(app, first.id, null, visit))
        val child = linkedPage(app, second.id, 0).rows.single()
        val invoice = linkedDetailPage(app, second.id, child.id, 0).rows.single()
        app = removeLinkedDetail(app, second.id, child.id, invoice)
        return applyAutomation(previewAutomation(app, second.id, child, child.values + ("status" to "booked")))
    }

    @Test fun restoreRemapsReceiptsInOrderWithoutPermissionOrRecreatingARemovedInvoice() {
        AppStore(context, null).use { db ->
            val original = db.sample()
            val history = db.automationReceipts(original, 0)
            assertEquals(listOf(true, false), history.map { it.present })
            val key = java.util.UUID.randomUUID().toString().toCharArray()
            try {
                val (bytes, _) = db.encryptedSnapshot(key)
                RestoreReview.unlock(bytes, key).restore(db)
            } finally { key.fill('\u0000') }
            var copy = db.all().single { it.id != original.id }
            assertEquals(AutomationAccess(0, false, 2), db.automationAccess(copy))
            assertTrue(db.automationAccess(original).allowed)
            val (first, second) = db.linkedPage(copy, null, 0).rows
            val cut = db.linkedPage(copy, first.id, 0).rows.single()
            val colour = db.linkedPage(copy, second.id, 0).rows.single()
            val invoice = db.linkedDetailPage(copy, first.id, cut.id, 0).rows.single()
            val mapped = db.automationReceipts(copy, 0)
            assertEquals(listOf(AutomationReceipt(2, cut.id, invoice.id),
                AutomationReceipt(2, colour.id, null)), mapped)
            assertNotEquals(history.first().detailId, invoice.id)
            assertTrue(history.none { it.childId == cut.id || it.childId == colour.id })
            assertEquals("70.00", invoice.values.getValue("amount"))
            db.enable(copy)
            val update = db.previewAutomation(copy, second.id, colour, colour.values + ("status" to "completed"))
            assertNull(update.detail)
            copy = db.applyAutomation(update)
            assertEquals(LinkedCounts(2, 2, 1), copy.linkedCounts)
            assertEquals(mapped, db.automationReceipts(copy, 0))
            val fresh = db.applyAutomation(db.previewAutomation(copy, second.id, null, visit))
            assertEquals(LinkedCounts(2, 3, 2), fresh.linkedCounts)
            assertEquals(3, db.automationAccess(fresh).completed)
            assertEquals(original, db.get(original.id))
            assertEquals(history, db.automationReceipts(original, 0))
        }
    }

    @Test fun activityPersistsAfterRemovingTheRecipeAndBadPositionsOrGrantsCannotBeRestored() {
        AppStore(context, null).use { db ->
            val original = db.change(db.sample(), "Remove automation")
            assertNull(original.definition.linked?.automation)
            assertFalse(db.automationAccess(original).allowed)
            val json = db.exportArchive().toString(Charsets.UTF_8)
            assertTrue(json.contains("\"version\":8"))
            assertTrue(json.contains("\"automationHistory\":[{\"order\":2,\"revision\":2,\"child\":1,\"detail\":1}]"))
            assertFalse(json.contains("generation"))
            assertFalse(json.contains("allowed"))
            for (bad in listOf(
                json.replaceFirst("\"version\":8", "\"version\":7"),
                json.replaceFirst("\"order\":2", "\"order\":1"),
                json.replaceFirst("\"order\":2", "\"order\":3"),
                json.replaceFirst("\"revision\":2", "\"revision\":3"),
                json.replaceFirst("\"child\":1", "\"child\":2"),
                json.replaceFirst("\"detail\":1", "\"detail\":2"),
                json.replaceFirst("\"order\":2", "\"allowed\":true,\"order\":2"),
            )) {
                assertNotEquals(json, bad)
                assertThrows(IllegalArgumentException::class.java) { db.restoreArchive(bad.toByteArray()) }
                assertEquals(listOf(original), db.all())
            }
            db.restoreArchive(json.toByteArray())
            val copy = db.all().single { it.id != original.id }
            assertEquals(AutomationAccess(0, false, 2), db.automationAccess(copy))
            assertThrows(IllegalArgumentException::class.java) { db.enable(copy) }
            assertEquals(listOf(true, false), db.automationReceipts(copy, 0).map { it.present })
            val readded = db.change(copy, action)
            assertEquals(AutomationAccess(0, false, 2), db.automationAccess(readded))
            db.enable(readded)
            assertTrue(db.automationAccess(readded).allowed)
            assertFalse(db.automationAccess(original).allowed)
        }
    }

    @Test fun deletingASourceOrAppClearsOnlyItsOwnHistoryAndNeverRecyclesTheGrant() {
        AppStore(context, null).use { db ->
            val app = db.sample()
            val owner = db.linkedPage(app, null, 0).rows.last()
            val child = db.linkedPage(app, owner.id, 0).rows.single()
            val after = db.removeLinked(app, owner.id, child)
            assertEquals(1, db.automationAccess(after).completed)
            assertTrue(db.automationReceipts(after, 0).single().present)
            db.deleteApp(after)
            val blank = db.change(db.create(base), action)
            assertNotEquals(app.id, blank.id)
            assertEquals(AutomationAccess(0, false, 0), db.automationAccess(blank))
            assertTrue(db.automationReceipts(blank, 0).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { db.automationAccess(after) }
        }
    }
}
