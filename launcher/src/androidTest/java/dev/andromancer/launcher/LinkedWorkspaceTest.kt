package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedWorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Make an app called Studio with customers and orders. Customers have name and phone. Orders have item, quantity and price. Total quantity times price per customer."
    private val second = "Build an app called Projects with projects and tasks. Projects have name. Tasks have description, hours and rate. Total hours times rate per project."

    private fun run(block: suspend CoroutineScope.(AppStore, Workspace) -> Unit) {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context) { _, _ ->
                    throw AssertionError("Unexpected model request")
                }
                settled()
                work.phone = PhoneModel.QWEN3
                block(db, work)
            }
        }
    }

    private suspend fun CoroutineScope.settled() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    @Test fun creationFromThePromptOrHomeRequiresTheCurrentReviewAndNeverCallsTheModel() = run { db, work ->
        work.create("", false)
        work.prompt = request
        work.propose(false)
        assertFalse(work.waiting)
        val cancelled = work.tool as LinkedTool
        val design = requireNotNull(cancelled.initial)
        assertEquals("Studio", design.title)
        work.home()
        work.createLinked(cancelled, design)
        assertNull(cancelled.reviewed)
        assertTrue(work.submitCommand(second))
        val active = work.tool as LinkedTool
        val candidate = requireNotNull(active.initial)
        assertEquals("Projects", candidate.title)
        work.createLinked(active, design)
        assertTrue(db.designs().isEmpty())
        active.review(null)
        work.createLinked(active, candidate)
        assertTrue(db.designs().isEmpty())
        active.review(candidate)
        work.createLinked(active, candidate)
        work.createLinked(active, candidate)
        settled()
        assertEquals(candidate, requireNotNull(work.current).definition)
        assertEquals(1, db.all().size)
        assertNull(work.tool)
        assertNull(active.reviewed)
        assertEquals(Page.Running, work.page)
        assertEquals(db.designs(), work.apps)
    }

    @Test fun staleScreensCannotSaveOrRemoveAndFormErrorsPreserveTheCurrentApp() = run { db, work ->
        work.create(request, true)
        val owner = work.tool as LinkedTool
        work.createLinked(owner, requireNotNull(owner.initial))
        settled()
        val app = requireNotNull(work.current)
        val parent = mutableMapOf("name" to "Sample", "phone" to "5550100")
        var callbacks = 0
        work.saveLinked(app, null, null, parent) { callbacks++ }
        parent["name"] = "Different"
        settled()
        val latest = requireNotNull(work.current)
        val row = work.linkedPage(latest, null, 0).rows.single()
        assertEquals("Sample", row.values["name"])
        work.saveLinked(app, null, null, parent) { fail("Stale save") }
        work.deleteLinked(app, null, row) { fail("Stale delete") }
        assertEquals(1, callbacks)
        work.saveLinked(latest, row.id, null, mapOf("item" to "Item", "price" to "invalid", "quantity" to "2")) {
            fail("Invalid child")
        }
        settled()
        assertNotNull(work.error)
        assertSame(latest, work.current)
        assertEquals(LinkedCounts(1, 0), db.get(app.id).linkedCounts)
        work.deleteLinked(latest, null, row) { callbacks++ }
        settled()
        assertEquals(2, callbacks)
        assertNull(work.error)
        assertEquals(LinkedCounts(0, 0), requireNotNull(work.current).linkedCounts)
    }

    @Test fun aRejectedCompositeOffersTheEditorWithoutFallingBackToAnotherApp() = run { db, work ->
        assertTrue(work.submitCommand(request + " Then send it to everyone."))
        val review = work.tool as LinkedTool
        assertNull(review.initial)
        assertNull(review.reviewed)
        assertNotNull(review.message)
        assertFalse(work.waiting)
        assertTrue(db.all().isEmpty())
        work.home()
        assertFalse(work.visible)
    }
}
