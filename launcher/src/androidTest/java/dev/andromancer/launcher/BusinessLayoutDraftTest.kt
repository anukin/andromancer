package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BusinessLayoutDraftTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun CoroutineScope.finish() {
        val pending = coroutineContext.job.children.toList()
        withTimeout(5000) { pending.joinAll() }
    }

    @Test fun changingLayoutInvalidatesAnInFlightCheckAndKeepsOnlyTheNewDesign() {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                finish()
                assertTrue(work.submitCommand("Build a business app called Arbor. Track clients and jobs. " +
                    "Total = fee. When completed, subtract 25 from the total."))
                val builder = work.tool as BusinessBuilder
                val initial = requireNotNull(builder.draft)
                builder.editExample(initial, "fee", "173.29")
                val prior = requireNotNull(builder.draft)
                val panels = prior.design.linked!!.screens().reversed()
                builder.requestCheck(prior)
                val start = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val check = launch {
                    builder.checkDraft(work, prior) {
                        start.complete(Unit)
                        release.await()
                        probeBusiness(context, it, prior.examples)
                    }
                }
                withTimeout(5000) { start.await() }
                builder.applyLayout(prior, panels)
                val changed = requireNotNull(builder.draft)
                assertNotSame(prior, changed)
                assertEquals(prior.examples, changed.examples)
                assertEquals("173.29", changed.examples["fee"])
                builder.applyLayout(prior, emptyList())
                release.complete(Unit)
                withTimeout(5000) { check.join() }
                assertNull(builder.proof)
                assertFalse(builder.checking)
                assertSame(changed, builder.draft)
                work.createBusiness(builder, prior)
                assertFalse(work.saving)
                assertTrue(db.all().isEmpty())
                builder.checkDraft(work, changed) { probeBusiness(context, it, changed.examples) }
                assertNotNull(builder.proof)
                work.createBusiness(builder, changed)
                finish()
                assertEquals(changed.design, db.all().single().definition)
                assertEquals(LinkedCounts(0, 0), db.all().single().linkedCounts)
                val backup = db.exportArchive().decodeToString()
                assertFalse("173.29" in backup)
                assertTrue("Arbor" in backup && "presentation" in backup)
            }
        }
    }

    @Test fun layoutCannotApproveInvalidExamplesOrResurrectAClosedDraft() {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                finish()
                assertTrue(work.submitCommand("Build a business app called Sample. Track clients and jobs. Total = fee / units."))
                val builder = work.tool as BusinessBuilder
                builder.editExample(requireNotNull(builder.draft), "units", "0")
                val prior = requireNotNull(builder.draft)
                val panels = prior.design.linked!!.screens().reversed()
                builder.applyLayout(prior, panels)
                val changed = requireNotNull(builder.draft)
                assertTrue(builder.changedExample)
                work.createBusiness(builder, changed)
                assertFalse(work.saving)
                builder.requestCheck(changed)
                builder.checkDraft(work, changed) { probeBusiness(context, it, changed.examples) }
                assertTrue(builder.failed)
                builder.applyLayout(changed, listOf(panels.first()))
                assertNotNull(builder.issue)
                assertSame(changed, builder.draft)
                work.createBusiness(builder, changed)
                assertFalse(work.saving)
                work.showTool(null)
                builder.applyLayout(changed, emptyList())
                assertNull(builder.draft)
                assertTrue(db.all().isEmpty())
            }
        }
    }
}
