package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedEditWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val definition = linkedDefinition("Salon", LinkedSpec("Clients",
        listOf(RecordField("name", ArgumentType.TEXT)), "Visits",
        listOf(RecordField("service", ArgumentType.TEXT), RecordField("charge", ArgumentType.DECIMAL)), "charge"))
    private val add = linkedEditRequest(requireNotNull(definition.linked), "Add decimal field hours to Visits with default 2")

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private fun session(test: suspend CoroutineScope.(Workspace, AppStore, SavedApp, Long) -> Unit) {
        AppStore(context, null).use { db ->
            val base = db.create(definition)
            val withClient = db.putLinked(base, null, null, mapOf("name" to "Example Client"))
            val row = db.linkedPage(withClient, null, 0).rows.single()
            val withVisit = db.putLinked(withClient, row.id, null, mapOf("service" to "Trim", "charge" to "35"))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                work.open(withVisit.design())
                settled()
                val current = requireNotNull(work.current)
                assertEquals(withVisit, current)
                test(work, db, current, row.id)
            }
        }
    }

    @Test fun onlyTheCurrentReviewedChangeCanBeAppliedOnce() = session { work, db, app, parent ->
        val original = db.linkedPage(app, parent, 0).rows.single()
        work.reviewLinkedEdit(app, add)
        assertFalse(work.saving)
        work.startLinkedEdit(app)
        work.reviewLinkedEdit(app, add)
        settled()
        val old = requireNotNull(work.linkedReview)
        assertEquals("35.00", old.oldTotal)
        assertEquals(1, old.affected)
        assertEquals(original, db.linkedPage(app, parent, 0).rows.single())
        work.dismissLinkedReview(close = false)
        work.applyLinkedEdit(old)
        assertFalse(work.saving)
        work.reviewLinkedEdit(app, add)
        settled()
        val current = requireNotNull(work.linkedReview)
        assertNotSame(old, current)
        work.applyLinkedEdit(old)
        work.applyLinkedEdit(current.copy())
        assertFalse(work.saving)
        assertSame(current, work.linkedReview)
        work.applyLinkedEdit(current)
        work.applyLinkedEdit(current)
        settled()
        assertNull(work.error)
        assertFalse(work.editingLinked)
        assertNull(work.linkedReview)
        val updated = requireNotNull(work.current)
        assertEquals(2, updated.revision)
        assertEquals(updated, db.get(app.id))
        assertEquals(updated.design(), work.apps.single())
        assertEquals(original.copy(values = original.values + ("hours" to "2.00")),
            db.linkedPage(updated, parent, 0).rows.single())
        assertEquals(listOf(2, 1), db.history(app.id))
    }

    @Test fun cancellingLeavingAndPausingInvalidatePendingAndReadyReviews() = session { work, db, app, _ ->
        val before = db.exportArchive()
        work.startLinkedEdit(app)
        work.reviewLinkedEdit(app, add)
        assertTrue(work.saving)
        work.endConversation()
        settled()
        assertNull(work.linkedReview)
        assertFalse(work.editingLinked)
        for (cancel in listOf<() -> Unit>({ work.dismissLinkedReview(true) }, work::endConversation, work::home)) {
            work.startLinkedEdit(app)
            work.reviewLinkedEdit(app, add)
            settled()
            val pending = requireNotNull(work.linkedReview)
            cancel()
            work.applyLinkedEdit(pending)
            assertNull(work.linkedReview)
            assertFalse(work.editingLinked)
            assertFalse(work.saving)
            assertArrayEquals(before, db.exportArchive())
        }
    }

    @Test fun externalRowChangeBlocksAnOtherwiseValidReview() = session { work, db, app, parent ->
        work.startLinkedEdit(app)
        work.reviewLinkedEdit(app, add)
        settled()
        val pending = requireNotNull(work.linkedReview)
        val later = db.putLinked(app, parent, null, mapOf("service" to "Wash", "charge" to "15"))
        work.applyLinkedEdit(pending)
        settled()
        assertNotNull(work.error)
        assertTrue(work.editingLinked)
        assertNull(work.linkedReview)
        assertEquals(later, db.get(app.id))
        assertEquals("50.00", db.linkedPage(later, parent, 0).total)
        assertEquals(listOf(1), db.history(app.id))
    }

    @Test fun dashboardSavesOnlyTheLivePreviewOnceAndLeavesRecordsAlone() = session { work, db, app, parent ->
        val chart = LinkedChart("Revenue", LinkedLevel.CHILDREN, ChartMetric.SUM, "charge")
        val original = db.linkedPage(app, parent, 0)
        val addChart = LinkedEdit.Chart(0, chart)
        work.reviewChart(app, addChart)
        settled()
        val discarded = requireNotNull(work.chartReview)
        work.dismissChartReview()
        work.saveChart(discarded) { fail("Discarded preview") }
        work.reviewChart(app, addChart)
        settled()
        val pending = requireNotNull(work.chartReview)
        work.endConversation()
        work.saveChart(pending) { fail("Expired preview") }
        assertNull(work.chartReview)
        assertEquals(app, db.get(app.id))
        work.reviewChart(app, addChart)
        settled()
        val ready = requireNotNull(work.chartReview)
        assertNotSame(app, ready.before)
        assertEquals(app, ready.before)
        work.saveChart(ready.copy()) { fail("Copied preview") }
        work.saveChart(pending) { fail("Replaced preview") }
        var saves = 0
        work.saveChart(ready) { saves++ }
        work.saveChart(ready) { saves++ }
        settled()
        assertNull(work.error)
        assertEquals(1, saves)
        assertNull(work.chartReview)
        val after = requireNotNull(work.current)
        assertEquals(2, after.revision)
        assertEquals(after, db.get(app.id))
        assertEquals(original, db.linkedPage(after, parent, 0))
        assertEquals("35.00", db.chartResult(after, chart).total)
        work.saveChart(ready) { fail("Replayed preview") }
        assertFalse(work.saving)
    }

    @Test fun dashboardApprovalStaysPinnedUntilTheNewDesignIsSelected() = session { work, db, app, _ ->
        val date = LocalDate.of(2028, 2, 29)
        val cards = db.saveHomeCards(emptyList(), listOf(HomeCard(app.design(), HomeTint.MINT)))
        assertEquals(1, db.dashboard(date).single().value)
        work.startLinkedEdit(app)
        work.reviewLinkedEdit(app, add)
        settled()
        assertEquals(1, db.dashboard(date).single().value)
        work.applyLinkedEdit(requireNotNull(work.linkedReview))
        settled()
        val next = requireNotNull(work.current)
        assertEquals(2, next.revision)
        assertNull(db.dashboard(date).single().value)
        assertThrows(IllegalArgumentException::class.java) { db.openCard(app.design()) }
        db.saveHomeCards(cards, listOf(cards.single().copy(source = next.design())))
        assertEquals(1, db.dashboard(date).single().value)
        assertEquals(next, db.openCard(next.design()))
    }
}
