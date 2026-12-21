package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** The owner, never the runtime, decides whether to switch drafting methods. */
class BusinessDraftRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Build a business app called Elm. Track clients and visits. Keep invoices."
    private val deadline = "The model reached its 50-second limit. Try a sample design or On device."

    private fun exercise(text: String = request, test: suspend (BusinessBuilder, Workspace) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                val startup = coroutineContext.job.children.toList()
                withTimeout(5000) { startup.joinAll() }
                work.phone = PhoneModel.QWEN3
                assertTrue(work.submitCommand(text))
                val tool = work.tool as BusinessBuilder
                assertEquals(BusinessQuestion.PRICING, tool.clarification?.question)
                tool.answerPrice(requireNotNull(tool.clarification), BusinessPrice.HOURS)
                test(tool, work)
                assertEquals(PhoneModel.QWEN3, work.phone)
                assertTrue(store.all().isEmpty())
            }
        }
    }

    @Test fun aDeadlineAndExplicitBuiltInChoiceKeepBothAnswers() =
        exercise("$request Give repeat customers a 7.5% discount.") { tool, work ->
            tool.answerFrequency(requireNotNull(tool.clarification), "4")
            tool.generate(work, requireNotNull(tool.generating)) { throw IllegalArgumentException(deadline) }
            assertNotNull(tool.issue)
            assertNull(tool.draft)
            assertNull(tool.generating)
            tool.prepare(false)
            assertNull("The price and repeat count were already chosen", tool.clarification?.question)
            val draft = requireNotNull(tool.draft)
            assertFalse(draft.model)
            assertEquals("hours * rate", draft.design.linked?.rule?.source)
            assertEquals(4, draft.design.linked?.rule?.every)
            assertEquals("7.50", draft.design.linked?.rule?.amount)
            tool.previous()
            assertEquals(BusinessQuestion.FREQUENCY, tool.clarification?.question)
            tool.answerFrequency(requireNotNull(tool.clarification), "3")
            assertEquals(3, tool.draft?.design?.linked?.rule?.every)
            assertNull(tool.generating)
        }

    @Test fun onlyTheMissingScreenNamesAreRequestedAfterAnInvalidResponse() =
        exercise("Build a business app called Elm. Keep invoices.") { tool, work ->
            tool.generate(work, requireNotNull(tool.generating)) { "malformed" }
            assertNull(tool.draft)
            tool.prepare(false)
            val names = requireNotNull(tool.clarification)
            assertEquals(BusinessQuestion.RECORDS, names.question)
            tool.answerRecords(names, "Students", "Lessons")
            assertEquals("hours * rate", tool.draft?.design?.linked?.formula)
            assertNull(tool.generating)
        }

    @Test fun anotherExplicitModelChoiceRespectsTheAnsweredPriceAndDiscardsOldCallbacks() = exercise { tool, work ->
        val stale = requireNotNull(tool.generating)
        tool.generate(work, stale) { throw IllegalStateException("Model unavailable") }
        assertNull(tool.draft)
        tool.prepare(true)
        assertEquals(BusinessPrice.HOURS, tool.generating?.brief?.pricing)
        assertNotSame(stale, tool.generating)
        tool.generate(work, stale) { fail("Replayed an expired model call"); "" }
        tool.generate(work, requireNotNull(tool.generating)) { "Elm|Clients|Visits|-|service|-|FEE" }
        assertEquals("hours * rate", tool.draft?.design?.linked?.formula)
        assertTrue(tool.draft!!.model)
    }

    @Test fun afterNamingScreensBackCanEditBothEarlierAnswersWithoutCallingTheModel() =
        exercise("Build a business app called Elm. Keep invoices. Give repeat customers a 7.5% discount.") { tool, work ->
            tool.answerFrequency(requireNotNull(tool.clarification), "4")
            tool.generate(work, requireNotNull(tool.generating)) { throw IllegalArgumentException(deadline) }
            tool.prepare(false)
            val names = requireNotNull(tool.clarification)
            assertEquals(BusinessQuestion.RECORDS, names.question)
            tool.answerRecords(names, "Students", "Lessons")
            assertEquals("hourly calculation retained", "hours * rate", tool.draft?.design?.linked?.rule?.source)
            assertEquals(4, tool.draft?.design?.linked?.rule?.every)
            tool.previous()
            assertEquals(BusinessQuestion.RECORDS, tool.clarification?.question)
            tool.previous()
            assertEquals("Back from names should reach the prior answer",
                BusinessQuestion.FREQUENCY, tool.clarification?.question)
            tool.previous()
            assertEquals(BusinessQuestion.PRICING, tool.clarification?.question)
            tool.answerPrice(requireNotNull(tool.clarification), BusinessPrice.ITEMS)
            tool.answerFrequency(requireNotNull(tool.clarification), "2")
            assertNull(tool.generating)
            val fresh = requireNotNull(tool.clarification)
            assertNotSame(names, fresh)
            tool.answerRecords(names, "Stale", "Values")
            assertSame(fresh, tool.clarification)
            tool.answerRecords(fresh, "Buyers", "Orders")
            val draft = requireNotNull(tool.draft)
            assertFalse(draft.model)
            assertEquals("Buyers", draft.design.linked?.parents)
            assertEquals("quantity * price", draft.design.linked?.rule?.source)
            assertEquals(2, draft.design.linked?.rule?.every)
            assertFalse(tool.eligible(draft))
            assertNull(tool.proof)
        }

    @Test fun editingOrLeavingDiscardsEverythingIncludingAnswersToAnIdenticalPrompt() = exercise { tool, work ->
        tool.generate(work, requireNotNull(tool.generating)) { throw IllegalArgumentException(deadline) }
        tool.revise(request)
        tool.prepare(false)
        assertEquals(BusinessQuestion.PRICING, tool.clarification?.question)
        tool.answerPrice(requireNotNull(tool.clarification), BusinessPrice.ITEMS)
        assertEquals("quantity * price", tool.draft?.design?.linked?.formula)
        tool.prepare(true)
        tool.answerPrice(requireNotNull(tool.clarification), BusinessPrice.HOURS)
        tool.generate(work, requireNotNull(tool.generating)) { throw IllegalArgumentException(deadline) }
        work.home()
        assertEquals("", tool.request)
        assertTrue(work.submitCommand(request))
        assertEquals(BusinessQuestion.PRICING, (work.tool as BusinessBuilder).clarification?.question)
    }
}
