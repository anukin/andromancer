package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LinkedGenerationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Make a salon app with clients and visits. Suggest fields. Total charge per client."
    private val output = "name,phone|service,date,stylist"

    private fun session(test: suspend CoroutineScope.(Workspace, AppStore) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                coroutineContext.job.children.toList().joinAll()
                work.phone = PhoneModel.QWEN3
                test(work, store)
            }
        }
    }

    @Test fun previewFromHomeCarriesNoDataAndRequiresCurrentApproval() = session { work, db ->
        val saved = db.create(linkedDefinition("Private Book 343", LinkedSpec("Secret Customers",
            listOf(RecordField("name", ArgumentType.TEXT)), "Entries", listOf(RecordField("what", ArgumentType.TEXT)))))
        db.putLinked(saved, null, null, mapOf("name" to "Sensitive Person 234"))
        val before = db.all()
        assertTrue(work.submitCommand(request))
        val tool = work.tool as LinkedModelTool
        tool.generate(work) { plan ->
            val sent = plan.prompt + plan.grammar + plan.example
            assertTrue(sent.contains("Salon app. Clients and their Visits."))
            assertTrue(sent.contains("\"service\""))
            for (secret in listOf("Private Book 343", "Secret Customers", "Sensitive Person 234")) {
                assertFalse(sent.contains(secret))
            }
            output
        }
        tool.generate(work) { error("Ran twice") }
        val review = work.tool as LinkedTool
        val design = requireNotNull(review.reviewed)
        assertEquals(before, db.all())
        assertEquals("charge", requireNotNull(design.linked).formula)
        work.createLinked(review, design.copy(title = "Changed"))
        assertEquals(before, db.all())
        work.createLinked(review, design)
        work.createLinked(review, design)
        val writes = coroutineContext.job.children.toList()
        assertEquals(1, writes.size)
        withTimeout(5_000) { writes.joinAll() }
        assertNull(work.error)
        assertEquals(2, db.all().size)
        assertEquals(design, work.current?.definition)
        assertNull(review.reviewed)
    }

    @Test fun cancelledOrFailedPreviewCannotCompleteIntoAnotherRequest() = session { work, db ->
        work.create(request, false)
        val old = work.tool as LinkedModelTool
        val gate = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { old.generate(work) { gate.await(); output } }
        work.endConversation()
        work.create(request, false)
        val current = work.tool as LinkedModelTool
        gate.complete(Unit)
        job.join()
        assertSame(current, work.tool)
        current.generate(work) { "name,phone|service,total_charge" }
        assertSame(current, work.tool)
        work.home()
        assertTrue(work.submitCommand(request))
        val cancelled = work.tool as LinkedModelTool
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { cancelled.generate(work) { awaitCancellation() } }
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        assertSame(cancelled, work.tool)
        work.endConversation()
        assertNull(work.tool)
        assertTrue(db.all().isEmpty())
    }

    @Test fun modelSwitchAndOrdinaryModeDoNotRunQwen() = session { work, db ->
        work.create(request, false)
        val running = work.tool as LinkedModelTool
        work.phone = PhoneModel.DROID
        running.generate(work) { error("Wrong model") }
        work.home()
        work.create(request, false)
        val manual = work.tool as LinkedTool
        assertNull(manual.reviewed)
        assertNotNull(manual.message)
        work.home()
        work.phone = PhoneModel.QWEN3
        work.create(request, true)
        assertTrue(work.tool is LinkedTool)
        assertTrue(db.all().isEmpty())
    }
}
