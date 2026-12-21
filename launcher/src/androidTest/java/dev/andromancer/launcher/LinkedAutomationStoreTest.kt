package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class LinkedAutomationStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val command = "When Visits.status becomes completed create Invoices with label from service and amount from net"

    private fun definition(): Definition {
        val source = requireNotNull(base.linked)
        val change = requireNotNull(source.automationRequest(command))
        return linkedDefinition(base.title, source.copy(automation = change.automation))
    }

    private fun AppStore.createBook() = create(definition())

    private fun AppStore.addClient(app: SavedApp, name: String = "Same name") =
        putLinked(app, null, null, mapOf("name" to name))

    private fun visit(service: String = "Trim", status: String = "pending", fee: String = "35.00") =
        mapOf("service" to service, "status" to status, "fee" to fee, "net" to fee)

    private fun AppStore.grant(app: SavedApp): SavedApp {
        val expected = automationAccess(app)
        assertFalse(expected.allowed)
        reviewAutomationAccess(app, expected, true).save(this)
        return get(app.id)
    }

    private fun AppStore.revoke(app: SavedApp): SavedApp {
        val expected = automationAccess(app)
        assertTrue(expected.allowed)
        reviewAutomationAccess(app, expected, false).save(this)
        return get(app.id)
    }

    @Test fun previewIsReadOnlyAndAutomationRunsOnMatchingCreateOnlyAfterLocalOptIn() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            val off = db.automationAccess(app)
            assertFalse(off.allowed)
            assertEquals(0, off.completed)

            val input = visit(status = "completed")
            val offReview = db.previewAutomation(app, owner, null, input)
            assertNull(offReview.detail)
            assertEquals(input, offReview.input)
            assertEquals(LinkedCounts(1, 0, 0), db.get(app.id).linkedCounts)
            assertEquals(app.recordVersion, db.get(app.id).recordVersion)
            app = db.applyAutomation(offReview)
            assertEquals(LinkedCounts(1, 1, 0), app.linkedCounts)
            assertTrue(db.automationReceipts(app, 0).isEmpty())

            app = db.grant(app)
            val reviewed = db.previewAutomation(app, owner, null, input)
            assertEquals(mapOf("label" to "Trim", "amount" to "35.00"), reviewed.detail)
            assertEquals(LinkedCounts(1, 1, 0), db.get(app.id).linkedCounts)
            assertEquals(app.recordVersion, db.get(app.id).recordVersion)
            app = db.applyAutomation(reviewed)
            val receipt = db.automationReceipts(app, 0).single()
            val child = db.linkedPage(app, owner, 0).rows.single { it.id == receipt.childId }
            val invoice = db.linkedDetailPage(app, owner, child.id, 0).rows.single()
            assertEquals("completed", child.values["status"])
            assertEquals(mapOf("label" to "Trim", "amount" to "35.00"), invoice.values)
            val receipts = db.automationReceipts(app, 0)
            assertEquals(1, receipts.size)
            assertEquals(invoice.id, receipt.detailId)
            assertTrue(receipt.present)
            assertEquals(1, db.automationAccess(app).completed)
        }
    }

    @Test fun falseToTrueChangeCreatesOnceAndCorrectionOrDeletedDetailCannotReplayReceipt() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.grant(app)
            val pending = db.previewAutomation(app, owner, null, visit())
            assertNull(pending.detail)
            app = db.applyAutomation(pending)
            var child = db.linkedPage(app, owner, 0).rows.single()
            assertTrue(db.linkedDetailPage(app, owner, child.id, 0).rows.isEmpty())

            var transition = db.previewAutomation(app, owner, child, visit(status = "completed"))
            assertEquals(mapOf("label" to "Trim", "amount" to "35.00"), transition.detail)
            app = db.applyAutomation(transition)
            child = db.linkedPage(app, owner, 0).rows.single()
            val invoice = db.linkedDetailPage(app, owner, child.id, 0).rows.single()
            assertEquals(1, db.automationReceipts(app, 0).size)

            val cancelled = visit(status = "cancelled")
            app = db.applyAutomation(db.previewAutomation(app, owner, child, cancelled))
            child = db.linkedPage(app, owner, 0).rows.single()
            transition = db.previewAutomation(app, owner, child, visit(status = "completed"))
            assertNull(transition.detail)
            app = db.applyAutomation(transition)
            assertEquals(1, db.automationReceipts(app, 0).size)
            assertEquals(1, db.linkedDetailPage(app, owner, child.id, 0).count)

            var freshChild = db.linkedPage(app, owner, 0).rows.single()
            app = db.removeLinkedDetail(app, owner, freshChild.id, invoice)
            val removedReceipt = db.automationReceipts(app, 0).single()
            assertFalse(removedReceipt.present)
            val reopen = db.previewAutomation(app, owner, freshChild, visit(status = "cancelled"))
            app = db.applyAutomation(reopen)
            freshChild = db.linkedPage(app, owner, 0).rows.single()
            val completedAgain = db.previewAutomation(app, owner, freshChild, visit(status = "completed"))
            assertNull(completedAgain.detail)
            app = db.applyAutomation(completedAgain)
            assertEquals(1, db.automationReceipts(app, 0).size)
            assertTrue(db.linkedDetailPage(app, owner, freshChild.id, 0).rows.isEmpty())
        }
    }

    @Test fun manualDetailBlocksAutomationAndDuplicateOwnerNamesStayIndependent() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            app = db.addClient(app)
            val (one, two) = db.linkedPage(app, null, 0).rows
            app = db.grant(app)

            val first = db.previewAutomation(app, one.id, null, visit(status = "completed"))
            app = db.applyAutomation(first)
            val firstVisit = db.linkedPage(app, one.id, 0).rows.single()
            assertEquals("Same name", db.linkedPage(app, null, 0).rows.first().values["name"])
            assertEquals(1, db.linkedDetailPage(app, one.id, firstVisit.id, 0).count)
            assertTrue(db.linkedPage(app, two.id, 0).rows.isEmpty())

            val second = db.previewAutomation(app, two.id, null, visit("Color", "pending"))
            app = db.applyAutomation(second)
            val secondVisit = db.linkedPage(app, two.id, 0).rows.single()
            val manual = db.putLinkedDetail(app, two.id, secondVisit.id, null,
                mapOf("label" to "Manual", "amount" to "5.00"))
            app = manual
            val complete = db.previewAutomation(app, two.id, secondVisit, visit("Color", "completed"))
            assertNull(complete.detail)
            app = db.applyAutomation(complete)
            assertEquals(1, db.linkedDetailPage(app, two.id, secondVisit.id, 0).count)
            assertEquals("Manual", db.linkedDetailPage(app, two.id, secondVisit.id, 0).rows.single().values["label"])
            assertEquals(1, db.automationReceipts(app, 0).size)
        }
    }

    @Test fun revokeAndRegrantInvalidateEveryOlderPreviewIncludingOneMadeWhileOff() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            val whileOff = db.previewAutomation(app, owner, null, visit(status = "completed"))
            app = db.grant(app)
            assertThrows(IllegalArgumentException::class.java) { db.applyAutomation(whileOff) }

            val old = db.previewAutomation(app, owner, null, visit(status = "completed"))
            app = db.revoke(app)
            app = db.grant(app)
            assertThrows(IllegalArgumentException::class.java) { db.applyAutomation(old) }
            val fresh = db.previewAutomation(app, owner, null, visit(status = "completed"))
            assertNotNull(fresh.detail)
            app = db.applyAutomation(fresh)
            assertEquals(1, db.linkedPage(app, owner, 0).count)
            assertEquals(1, db.automationReceipts(app, 0).size)
        }
    }

    @Test fun competingPreviewStalesAndDirectRecordWritesCannotBypassAnAllowedAutomation() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.grant(app)
            assertThrows(IllegalArgumentException::class.java) {
                db.putLinked(app, owner, null, visit(status = "completed"))
            }

            val first = db.previewAutomation(app, owner, null, visit("Trim", "completed"))
            val competing = db.previewAutomation(app, owner, null, visit("Color", "completed"))
            app = db.applyAutomation(first)
            assertThrows(IllegalArgumentException::class.java) { db.applyAutomation(competing) }
            assertEquals(1, db.linkedPage(app, owner, 0).count)
            assertEquals(1, db.get(app.id).linkedCounts?.details)
        }
    }

    @Test fun staleAndCrossStorePermissionReviewsFailAndDesignRevisionRevokesAccess() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            val access = db.automationAccess(app)
            val stale = db.reviewAutomationAccess(app, access, true)
            val competing = db.reviewAutomationAccess(app, access, true)
            stale.save(db)
            assertThrows(IllegalArgumentException::class.java) { competing.save(db) }
        }
        AppStore(context, null).use { first ->
            val app = first.createBook()
            val approval = first.reviewAutomationAccess(app, first.automationAccess(app), true)
            AppStore(context, null).use { second ->
                second.createBook()
                assertThrows(IllegalArgumentException::class.java) { approval.save(second) }
            }
        }
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            app = db.grant(app)
            assertTrue(db.automationAccess(app).allowed)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            val stalePreview = db.previewAutomation(app, owner, null, visit(status = "completed"))
            app = db.applyLinkedEdit(db.reviewLinkedEdit(app,
                LinkedEdit.Rename(LinkedLevel.CHILDREN, "status", "stage")))
            assertFalse(db.automationAccess(app).allowed)
            assertThrows(IllegalArgumentException::class.java) { db.applyAutomation(stalePreview) }
        }
    }

    @Test fun anotherAppHasIndependentAccessAndReceipts() {
        AppStore(context, null).use { db ->
            var first = db.createBook()
            var second = db.createBook()
            first = db.addClient(first)
            second = db.addClient(second)
            val firstOwner = db.linkedPage(first, null, 0).rows.single().id
            val secondOwner = db.linkedPage(second, null, 0).rows.single().id
            first = db.grant(first)
            assertTrue(db.automationAccess(first).allowed)
            assertFalse(db.automationAccess(second).allowed)
            first = db.applyAutomation(db.previewAutomation(first, firstOwner, null, visit(status = "completed")))
            val noConsent = db.previewAutomation(second, secondOwner, null, visit(status = "completed"))
            assertNull(noConsent.detail)
            second = db.applyAutomation(noConsent)
            assertEquals(1, db.automationReceipts(first, 0).size)
            assertTrue(db.automationReceipts(second, 0).isEmpty())
            val secondVisit = db.linkedPage(second, secondOwner, 0).rows.single()
            assertTrue(db.linkedDetailPage(second, secondOwner, secondVisit.id, 0).rows.isEmpty())
        }
    }

    @Test fun detailInsertFailureRollsBackTheChildAndReceipt() {
        AppStore(context, null).use { db ->
            var app = db.createBook()
            app = db.addClient(app)
            val owner = db.linkedPage(app, null, 0).rows.single().id
            app = db.grant(app)
            val review = db.previewAutomation(app, owner, null, visit(status = "completed"))
            val initial = db.exportArchive()
            db.writableDatabase.execSQL("""CREATE TRIGGER block_automation_detail BEFORE INSERT ON linked_details
                BEGIN SELECT RAISE(ABORT,'synthetic automation failure'); END""")
            val error = assertThrows(IllegalStateException::class.java) { db.applyAutomation(review) }
            assertEquals("Could not access saved apps. Please try again.", error.message)
            assertFalse(error.message.orEmpty().contains("synthetic automation failure"))
            assertArrayEquals(initial, db.exportArchive())
            val after = db.get(app.id)
            assertEquals(app, after)
            assertEquals(LinkedCounts(1, 0, 0), after.linkedCounts)
            assertTrue(db.linkedPage(after, owner, 0).rows.isEmpty())
            assertTrue(db.automationReceipts(after, 0).isEmpty())
        }
    }
}
