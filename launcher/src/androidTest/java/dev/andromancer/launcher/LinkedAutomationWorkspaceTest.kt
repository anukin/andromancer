package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedAutomationWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val base = requireNotNull(linkedChainRequest(SALON_PRICING_EXAMPLE))
    private val action = "When Visits.status becomes completed create Invoices with label from service and amount from net"
    private val pricing = "For Visits when status is completed take 10% off fee into net every 5 matches"
    private val input = mapOf("service" to "Colour", "status" to "completed", "fee" to "70")

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private fun session(test: suspend CoroutineScope.(Workspace, AppStore, SavedApp, Long) -> Unit) {
        AppStore(context, null).use { db ->
            var app = db.create(base)
            for (text in listOf(pricing, action, "Chart Issued as sum Invoices.amount by root",
                "Calculate Uninvoiced as Visits.net minus Invoices.amount")) {
                val edit = linkedEditRequest(requireNotNull(app.definition.linked), text)
                app = db.applyLinkedEdit(db.reviewLinkedEdit(app, edit))
            }
            app = db.putLinked(app, null, null, mapOf("name" to "Lee Example"))
            val owner = db.linkedPage(app, null, 0).rows.single().id
            repeat(4) { app = db.putLinked(app, owner, null, input + ("net" to "70.00")) }
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                work.open(app.design())
                settled()
                test(work, db, requireNotNull(work.current), owner)
            }
        }
    }

    @Test fun pauseDiscardAndASecondTapCannotResurrectPermission() = session { work, db, app, _ ->
        val off = db.automationAccess(app)
        val original = db.exportArchive()
        work.reviewAutomationAccess(app, off, true) { fail("Finished after pause") }
        work.endConversation()
        settled()
        assertNull(work.automationAccessReview)
        work.reviewAutomationAccess(app, off, true) {}
        settled()
        val discarded = requireNotNull(work.automationAccessReview)
        work.dismissAutomationAccess()
        work.saveAutomationAccess(discarded) { fail("Used discarded grant") }
        work.reviewAutomationAccess(app, off, true) {}
        settled()
        val suspended = requireNotNull(work.automationAccessReview)
        work.endConversation()
        work.saveAutomationAccess(suspended) { fail("Used expired grant") }
        assertEquals(off, db.automationAccess(app))
        work.reviewAutomationAccess(app, off, true) {}
        settled()
        val ready = requireNotNull(work.automationAccessReview)
        work.saveAutomationAccess(discarded) { fail("Used replaced grant") }
        var confirmations = 0
        repeat(2) { work.saveAutomationAccess(ready) { confirmations++ } }
        settled()
        assertEquals(1, confirmations)
        assertNull(work.error)
        assertEquals(AutomationAccess(1, true, 0), db.automationAccess(app))
        assertArrayEquals(original, db.exportArchive())
        work.reviewAutomationAccess(app, db.automationAccess(app), false) {}
        settled()
        work.saveAutomationAccess(requireNotNull(work.automationAccessReview)) {}
        settled()
        assertEquals(AutomationAccess(2, false, 0), db.automationAccess(app))
        assertArrayEquals(original, db.exportArchive())
    }

    @Test fun acceptOnlyTheReviewedDiscountAndShowBothRecordsInTheDashboardAndBalance() =
        session { work, db, app, owner ->
            db.reviewAutomationAccess(app, db.automationAccess(app), true).save(db)
            val chart = requireNotNull(app.definition.linked).charts.single()
            assertEquals("0.00", db.chartResult(app, chart).total)
            work.previewLinkedRecord(app, owner, null, null, input) { _, price, action ->
                assertEquals("63.00", price?.proposed)
                assertEquals(mapOf("label" to "Colour", "amount" to "63.00"), action?.detail)
            }
            settled()
            val old = requireNotNull(work.automationPreview)
            work.endConversation()
            work.saveLinked(app, owner, null, old.input, automation = old) { fail("Saved after pause") }
            assertEquals(app, db.get(app.id))
            work.previewLinkedRecord(app, owner, null, null, input) { _, _, _ -> }
            settled()
            val latest = requireNotNull(work.automationPreview)
            assertNotSame(old, latest)
            work.saveLinked(app, owner, null, old.input, automation = old) { fail("Used stale preview") }
            work.saveLinked(app, owner, null, latest.input + ("net" to "70.00"), automation = latest) { fail("Changed fee") }
            work.saveLinked(app, owner + 1, null, latest.input, automation = latest) { fail("Changed owner") }
            work.saveLinked(app, owner, null, latest.input) { fail("Ignored automation") }
            assertFalse(work.saving)
            assertEquals(app, db.get(app.id))
            var writes = 0
            repeat(2) { work.saveLinked(app, owner, null, latest.input, automation = latest) { writes++ } }
            settled()
            assertNull(work.error)
            assertNull(work.automationPreview)
            assertEquals(1, writes)
            val saved = requireNotNull(work.current)
            assertEquals(LinkedCounts(1, 5, 1), saved.linkedCounts)
            assertEquals(app.recordVersion + 2, saved.recordVersion)
            assertEquals(LinkedBalance("343.00", "63.00", "280.00"),
                db.linkedPage(saved, null, 0).balances.getValue(owner))
            assertEquals("63.00", db.chartResult(saved, chart).total)
            val result = db.chartPage(saved, chart, null, 0).rows.single()
            val receipt = db.automationReceipts(saved, 0).single()
            assertEquals(receipt.detailId, result.row.id)
            assertEquals(receipt.childId, result.owner?.id)
            assertEquals(owner, result.root?.id)
            assertEquals(latest.detail, result.row.values)
        }
}
