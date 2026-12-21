package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BusinessBuilderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Build an app called Supply. Track suppliers and deliveries with quantity and price. Keep invoices."
    private val answer = "Print|Stores|Orders|region|material|style|FEE"

    private suspend fun CoroutineScope.idle() {
        val children = coroutineContext.job.children.toList()
        withTimeout(5000) { children.joinAll() }
    }

    private fun exercise(test: suspend CoroutineScope.(Workspace, AppStore) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                idle()
                test(work, store)
            }
        }
    }

    @Test fun previewIsReadOnlyAndAnApprovedDraftCreatesUsableScreensWithExactTotals() = exercise { work, store ->
        assertTrue(work.submitCommand(request))
        val builder = work.tool as BusinessBuilder
        val draft = requireNotNull(builder.draft)
        assertTrue(store.all().isEmpty())
        work.createBusiness(builder, draft.copy())
        assertFalse(work.saving)
        work.createBusiness(builder, draft)
        work.createBusiness(builder, draft)
        idle()
        val app = requireNotNull(work.current)
        assertEquals("Supply", app.definition.title)
        assertEquals(1, store.all().size)
        assertNull(builder.draft)
        val base = store.putLinked(app, null, null, mapOf("name" to "Synthetic Supplier"))
        val owner = store.linkedPage(base, null, 0).rows.single()
        val full = store.putLinked(base, owner.id, null, mapOf("description" to "Paper", "date" to "2028-03-05",
            "status" to "completed", "quantity" to "3", "price" to "9.25"))
        val page = store.linkedPage(full, owner.id, 0)
        assertEquals("27.75", page.total)
        val id = page.rows.single().id
        val saved = store.putLinkedDetail(full, owner.id, id, null, mapOf("label" to "Paper",
            "date" to "2028-03-06", "amount" to "12.50"))
        val reopened = store.get(saved.id)
        assertEquals("12.50", store.linkedDetailPage(reopened, owner.id, id, 0).total)
        assertEquals("27.75", store.linkedPage(reopened, owner.id, 0).total)
        assertEquals(LinkedCounts(1, 1, 1), reopened.linkedCounts)
    }

    @Test fun modelSeesRequestButNoSavedTitleOrRecordAndCannotSaveAcrossARevision() = exercise { work, store ->
        val other = store.create(linkedDefinition("Hidden project", LinkedSpec("Clients",
            listOf(RecordField("name", ArgumentType.TEXT)), "Tasks", listOf(RecordField("label", ArgumentType.TEXT)))))
        store.putLinked(other, null, null, mapOf("name" to "Private Example"))
        val before = store.exportArchive()
        work.phone = PhoneModel.QWEN3
        work.create(request, false)
        val builder = work.tool as BusinessBuilder
        val plan = requireNotNull(builder.generating)
        builder.generate(work, plan) {
            val sent = it.prompt + it.grammar + it.example
            assertTrue(request in sent)
            assertFalse("Private Example" in sent)
            assertFalse("Hidden project" in sent)
            answer
        }
        val proposal = requireNotNull(builder.draft)
        assertTrue(proposal.model)
        assertEquals("Supply", proposal.design.title)
        assertEquals("material", proposal.design.linked!!.childFields.first().name)
        assertArrayEquals(before, store.exportArchive())
        builder.revise(request)
        work.createBusiness(builder, proposal)
        assertFalse(work.saving)
        builder.prepare(true)
        builder.generate(work, requireNotNull(builder.generating)) { work.home(); answer }
        assertNull(builder.draft)
        assertEquals("", builder.request)
        assertArrayEquals(before, store.exportArchive())
    }

    @Test fun changingModelCancellingOrReceivingMalformedOutputKeepsTheLibraryEmpty() = exercise { work, store ->
        work.phone = PhoneModel.QWEN3
        work.submitCommand(request)
        val builder = work.tool as BusinessBuilder
        builder.generate(work, requireNotNull(builder.generating)) { "BAD" }
        assertNotNull(builder.issue)
        assertEquals(request, builder.request)
        assertNull(builder.draft)
        builder.prepare(true)
        builder.generate(work, requireNotNull(builder.generating)) { work.phone = PhoneModel.DROID; answer }
        assertNull(builder.draft)
        work.phone = PhoneModel.QWEN3
        builder.prepare(true)
        val stale = requireNotNull(builder.generating)
        builder.generate(work, stale) { builder.revise("Revised"); answer }
        assertNull(builder.draft)
        assertEquals("Revised", builder.request)
        work.home()
        work.submitCommand("$request Send it.")
        val refused = work.tool as BusinessBuilder
        assertNull(refused.generating)
        assertNull(refused.draft)
        assertNotNull(refused.issue)
        assertTrue(store.all().isEmpty())
    }

    @Test fun aChangedAnswerExpiresTheOldReviewAndPausingAbandonsTheConversation() = exercise { work, store ->
        val prompt = "Build a business app called Juniper. Include invoices."
        assertTrue(work.submitCommand(prompt))
        val tool = work.tool as BusinessBuilder
        tool.answerRecords(requireNotNull(tool.clarification), "Members", "Courses")
        val price = requireNotNull(tool.clarification)
        tool.answerPrice(price, BusinessPrice.HOURS)
        val old = requireNotNull(tool.draft)
        tool.previous()
        tool.answerPrice(requireNotNull(tool.clarification), BusinessPrice.ITEMS)
        work.createBusiness(tool, old)
        assertFalse(work.saving)
        assertTrue(store.all().isEmpty())
        val approved = requireNotNull(tool.draft)
        work.createBusiness(tool, approved)
        idle()
        assertEquals("quantity * price", work.current?.definition?.linked?.formula)
        work.home()
        assertTrue(work.submitCommand(prompt))
        val paused = work.tool as BusinessBuilder
        val turn = requireNotNull(paused.clarification)
        work.endConversation()
        paused.answerRecords(turn, "Clients", "Visits")
        assertNull(paused.clarification)
        assertNull(paused.draft)
        assertEquals(1, store.all().size)
    }

    @Test fun theWordRegularMustBeResolvedBeforeSavingAnyRepeatPolicy() = exercise { work, store ->
        val text = "Build a salon management app. Track customers and visits with a fee. " +
            "Give regular customers 10% off every fifth visit."
        assertTrue(work.submitCommand(text))
        val tool = work.tool as BusinessBuilder
        val preview = requireNotNull(tool.draft)
        work.createBusiness(tool, preview)
        idle()
        assertTrue("Needs agreement on per-customer eligibility", store.all().isEmpty())
        tool.confirmRepeat(preview)
        assertTrue(tool.eligible(preview))
        tool.prepare(false)
        val fresh = requireNotNull(tool.draft)
        tool.confirmRepeat(preview)
        assertFalse(tool.eligible(fresh))
        tool.confirmRepeat(fresh)
        work.createBusiness(tool, fresh)
        idle()
        assertEquals(5, store.all().single().definition.linked?.rule?.every)
    }

    @Test fun aProofBelongsToOneDraftAndAFailedCheckCannotSave() = exercise { work, store ->
        assertTrue(work.submitCommand(request))
        val tool = work.tool as BusinessBuilder
        val draft = requireNotNull(tool.draft)
        tool.checkDraft(work, draft) {
            work.createBusiness(tool, draft)
            assertFalse(work.saving)
            tool.revise(request)
            tool.prepare(false)
            BusinessProof(listOf("Stale result"))
        }
        assertNull(tool.proof)
        val current = requireNotNull(tool.draft)
        assertNotSame(draft, current)
        tool.checkDraft(work, current) { throw IllegalStateException("Sample-only failure") }
        assertTrue(tool.failed)
        assertNull(tool.issue)
        work.createBusiness(tool, current)
        assertFalse(work.saving)
        assertTrue(store.all().isEmpty())
        tool.prepare(false)
        assertFalse(tool.failed)
        val fresh = requireNotNull(tool.draft)
        tool.checkDraft(work, fresh) { probeBusiness(context, it) }
        assertTrue(tool.proof!!.checks.isNotEmpty())
        assertTrue(store.all().isEmpty())
        work.createBusiness(tool, fresh)
        idle()
        assertNull(tool.proof)
        val app = store.all().single()
        assertEquals(LinkedCounts(0, 0, 0), app.linkedCounts)
    }

    @Test fun disposalAndCancellationNeverTransferChecksBetweenApps() = exercise { work, store ->
        work.submitCommand(request)
        val tool = work.tool as BusinessBuilder
        val draft = requireNotNull(tool.draft)
        try {
            tool.checkDraft(work, draft) { throw CancellationException() }
            fail("Cancellation was suppressed")
        } catch (_: CancellationException) {
            assertFalse(tool.checking)
            assertFalse(tool.failed)
            assertNull(tool.proof)
        }
        tool.checkDraft(work, draft) {
            work.home()
            BusinessProof(listOf("Should expire"))
        }
        assertNull(tool.proof)
        assertNull(tool.draft)
        assertTrue(store.all().isEmpty())
    }
}
