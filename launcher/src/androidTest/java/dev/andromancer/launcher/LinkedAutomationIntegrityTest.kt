package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedAutomationIntegrityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val design = base.editedLinkedDesign(linkedEditRequest(requireNotNull(base.linked),
        "When Visits.status becomes completed create Invoices with label from service and amount from net"))
    private val client = mapOf("name" to "Jamie Example")
    private val visit = mapOf("service" to "Cut", "status" to "completed", "fee" to "35.00", "net" to "35.00")

    private fun AppStore.allowed(): Pair<SavedApp, Long> {
        val app = putLinked(create(design), null, null, client)
        reviewAutomationAccess(app, automationAccess(app), true).save(this)
        return app to linkedPage(app, null, 0).rows.single().id
    }

    @Test fun aFailedReceiptRollsBackAnUpdateAndItsInvoiceAndKeepsEarlierEvents() {
        AppStore(context, null).use { db ->
            val (start, owner) = db.allowed()
            var app = db.applyAutomation(db.previewAutomation(start, owner, null, visit))
            app = db.applyAutomation(db.previewAutomation(app, owner, null, visit + ("status" to "booked")))
            val row = db.linkedPage(app, owner, 0).rows.last()
            val preview = db.previewAutomation(app, owner, row, visit)
            assertEquals("35.00", requireNotNull(preview.detail)["amount"])
            val initial = db.exportArchive()
            val earlier = db.automationReceipts(app, 0).single()
            db.writableDatabase.execSQL("""CREATE TRIGGER block_new_receipt BEFORE INSERT ON linked_automation_receipts
                BEGIN SELECT RAISE(ABORT,'synthetic receipt failure'); END""")
            val issue = assertThrows(IllegalStateException::class.java) { db.applyAutomation(preview) }
            assertEquals("Could not access saved apps. Please try again.", issue.message)
            assertArrayEquals(initial, db.exportArchive())
            assertEquals(app, db.get(app.id))
            assertEquals("booked", db.linkedPage(app, owner, 0).rows.last().values.getValue("status"))
            assertEquals(listOf(earlier), db.automationReceipts(app, 0))
            assertEquals(0, db.linkedDetailPage(app, owner, row.id, 0).count)
        }
    }

    @Test fun identicalInputsInAnotherStoreNeverAuthorizeAnEventAndDraftMutationHasNoEffect() {
        AppStore(context, null).use { first ->
            val (app, owner) = first.allowed()
            val draft = visit.toMutableMap()
            val review = first.previewAutomation(app, owner, null, draft)
            draft["net"] = "0.00"
            assertEquals("35.00", review.input["net"])
            assertEquals("35.00", requireNotNull(review.detail)["amount"])
            AppStore(context, null).use { second ->
                val (twin, sameId) = second.allowed()
                assertEquals(app, twin)
                assertEquals(owner, sameId)
                assertThrows(IllegalArgumentException::class.java) { second.applyAutomation(review) }
                assertEquals(twin, second.get(twin.id))
                assertTrue(second.automationReceipts(twin, 0).isEmpty())
            }
            val saved = first.applyAutomation(review)
            assertEquals(1, first.automationReceipts(saved, 0).size)
            assertEquals(LinkedCounts(1, 1, 1), saved.linkedCounts)
        }
    }

    @Test fun historyPagesStayDistinctAndEventsSurviveRestoreWithTheLatestFirst() {
        AppStore(context, null).use { db ->
            val (start, owner) = db.allowed()
            var app = start
            repeat(LINKED_PAGE_SIZE + 1) { index ->
                val values = visit + ("service" to "Cut $index")
                app = db.applyAutomation(db.previewAutomation(app, owner, null, values))
            }
            val original = app
            db.restoreArchive(db.exportArchive())
            val copy = db.all().single { it.id != original.id }
            for (source in listOf(original, copy)) {
                val first = db.automationReceipts(source, 0)
                val last = db.automationReceipts(source, LINKED_PAGE_SIZE)
                assertEquals(25, first.size)
                assertEquals(1, last.size)
                assertEquals(26, (first + last).map { it.childId }.toSet().size)
                val parent = db.linkedPage(source, null, 0).rows.single().id
                assertEquals("Cut 25", db.linkedDetailPage(source, parent, first.first().childId, 0)
                    .rows.single().values.getValue("label"))
                assertEquals("Cut 0", db.linkedDetailPage(source, parent, last.single().childId, 0)
                    .rows.single().values.getValue("label"))
                assertThrows(IllegalArgumentException::class.java) { db.automationReceipts(source, 1) }
                assertEquals(26, db.automationAccess(source).completed)
            }
            assertFalse(db.automationAccess(copy).allowed)
            assertTrue(db.automationAccess(original).allowed)
        }
    }

    @Test fun fullDestinationRejectsTheCombinedSaveButAnOffVisitRemainsPossible() {
        AppStore(context, null).use { db ->
            val empty = db.create(design)
            val line = mapOf("label" to "Manual", "amount" to "0.01")
            db.transaction(true) {
                insertLinkedArchive(empty.id, requireNotNull(design.linked), listOf(
                    LinkedGroup(client, listOf(visit), listOf(List(MAX_LINKED_DETAILS) { line }))))
            }
            val app = db.get(empty.id)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db)
            val issue = assertThrows(IllegalArgumentException::class.java) { db.previewAutomation(app, owner, null, visit) }
            assertEquals("No space left in Invoices. Review the automation.", issue.message)
            assertEquals(app, db.get(app.id))
            assertTrue(db.automationReceipts(app, 0).isEmpty())
            db.reviewAutomationAccess(app, db.automationAccess(app), false).save(db)
            val off = db.previewAutomation(app, owner, null, visit)
            assertNull(off.detail)
            val saved = db.applyAutomation(off)
            assertEquals(LinkedCounts(1, 2, MAX_LINKED_DETAILS), saved.linkedCounts)
        }
    }
}
