package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedEditSessionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val design = BusinessBuilder("Build a studio app called Pine. Track artists and sessions with a fee. Show weekly earnings.")
        .draft!!.design

    private suspend fun CoroutineScope.idle() {
        val children = coroutineContext.job.children.toList()
        withTimeout(5000) { children.joinAll() }
    }

    private fun runEdit(block: suspend CoroutineScope.(Workspace, AppStore, SavedApp, Long) -> Unit) {
        AppStore(context, null).use { store ->
            val base = store.putLinked(store.create(design), null, null, mapOf("name" to "Ellis Example"))
            val owner = store.linkedPage(base, null, 0).rows.single()
            val app = store.putLinked(base, owner.id, null, mapOf("description" to "Painting",
                "date" to "2028-05-04", "status" to "completed", "fee" to "48.25"))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                idle()
                assertTrue(work.submitCommand("Edit Pine. Add notes"))
                idle()
                assertTrue(work.editingLinked)
                assertEquals("Add notes", work.editRequest)
                assertNull(work.priorEdit)
                block(work, store, app, owner.id)
            }
        }
    }

    @Test fun reviewedFollowupKeepsIdentityDateValuesSummaryAndDrillUntilClosing() = runEdit { work, store, app, id ->
        val initial = store.exportArchive()
        val before = store.linkedPage(app, id, 0).rows.single()
        val edit = LinkedEditConversation.begin(app.definition.linked!!, work.editRequest)
            .answer("Sessions").answer("Text").answer("None").edit!!
        work.reviewLinkedEdit(work.current!!, edit)
        idle()
        val review = requireNotNull(work.linkedReview)
        assertEquals(1, review.affected)
        assertEquals("48.25", review.oldTotal)
        assertEquals("48.25", review.newTotal)
        assertArrayEquals(initial, store.exportArchive())
        work.applyLinkedEdit(review.copy(), true)
        assertFalse(work.saving)
        work.applyLinkedEdit(review, true)
        idle()
        val second = requireNotNull(work.current)
        assertTrue(work.editingLinked)
        assertEquals(2, second.revision)
        assertEquals("", work.editRequest)
        assertEquals(edit, work.priorEdit)
        val next = LinkedEditConversation.begin(second.definition.linked!!, "Rename it to session notes", work.priorEdit)
        work.reviewLinkedEdit(second, requireNotNull(next.edit))
        idle()
        val followup = requireNotNull(work.linkedReview)
        work.applyLinkedEdit(review, true)
        assertFalse(work.saving)
        work.applyLinkedEdit(followup)
        idle()
        assertFalse(work.editingLinked)
        assertNull(work.priorEdit)
        val saved = store.get(app.id)
        val after = store.linkedPage(saved, id, 0).rows.single()
        assertEquals(before.id, after.id)
        assertEquals(before.values + ("session_notes" to "None"), after.values)
        assertEquals(listOf(3, 2, 1), store.history(saved.id))
        val chart = saved.definition.linked!!.charts.single()
        assertEquals("48.25", store.chartResult(saved, chart).total)
        assertEquals(after, store.chartPage(saved, chart, "2028-05-01", 0).rows.single().row)
        work.startLinkedEdit(work.current!!)
        assertNull(work.priorEdit)
        assertEquals("", work.editRequest)
    }

    @Test fun savingAChangedDefaultCannotWinAfterSomeoneElseUpdatesTheRecord() = runEdit { work, store, app, id ->
        val change = LinkedEditConversation.begin(app.definition.linked!!, "Add notes to Sessions")
            .answer("Text").answer("Unknown").edit!!
        work.reviewLinkedEdit(work.current!!, change)
        idle()
        val pending = work.linkedReview!!
        val row = store.linkedPage(app, id, 0).rows.single()
        val fresh = store.putLinked(app, id, row, row.values + ("fee" to "58.00"))
        work.applyLinkedEdit(pending, true)
        idle()
        assertNotNull(work.error)
        assertNull(work.priorEdit)
        assertEquals(fresh, store.get(app.id))
        assertEquals("58.00", store.linkedPage(fresh, id, 0).total)
        work.endConversation()
        assertFalse(work.editingLinked)
        assertEquals("", work.editRequest)
    }

    @Test fun leavingAnEditEndsTheScopeOfItAndClearsItsDraft() = runEdit { work, store, app, _ ->
        val rename = LinkedEditConversation.begin(app.definition.linked!!, "Rename fee to price").edit!!
        work.reviewLinkedEdit(work.current!!, rename)
        idle()
        work.applyLinkedEdit(requireNotNull(work.linkedReview), true)
        idle()
        assertEquals(rename, work.priorEdit)
        work.endConversation()
        assertNull(work.priorEdit)
        assertFalse(work.editingLinked)
        assertEquals(2, store.get(app.id).revision)
    }
}
