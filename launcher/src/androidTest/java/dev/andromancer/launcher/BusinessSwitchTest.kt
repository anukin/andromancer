package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BusinessSwitchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val words = "Build a business app called Fern. Keep invoices. Give 10% off every second completed visit."

    private fun exercise(test: suspend (Workspace, BusinessBuilder, BusinessPlanner) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                val jobs = coroutineContext.job.children.toList()
                withTimeout(5000) { jobs.joinAll() }
                work.phone = PhoneModel.QWEN3
                assertTrue(work.submitCommand(words))
                val builder = work.tool as BusinessBuilder
                builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.FEE)
                test(work, builder, requireNotNull(builder.generating))
                assertEquals(PhoneModel.QWEN3, work.phone)
                assertTrue(store.all().isEmpty())
            }
        }
    }

    @Test fun manualSwitchInFlightKeepsTermsAndCannotBeOverwrittenByALateResult() = exercise { work, builder, plan ->
        builder.generate(work, plan) {
            builder.stopDesign(plan, useBuiltIn = true)
            val names = requireNotNull(builder.clarification)
            assertEquals(BusinessQuestion.RECORDS, names.question)
            builder.answerRecords(names, "Members", "Haircuts")
            "Fern|People|Bookings|-|task|-|COST"
        }
        val draft = requireNotNull(builder.draft)
        assertFalse(draft.model)
        val spec = requireNotNull(draft.design.linked)
        assertEquals("Members", spec.parents)
        assertEquals("Haircuts", spec.children)
        assertEquals("fee", spec.rule?.source)
        assertEquals(2, spec.rule?.every)
        builder.stopDesign(plan, false)
        assertSame(draft, builder.draft)
        assertNull(builder.generating)
        assertNull(builder.issue)
    }

    @Test fun cancellationCanResumeOnlyTheSameRequestAndDoesNotReenterTheEngine() = exercise { work, builder, plan ->
        builder.stopDesign(plan, useBuiltIn = false)
        builder.generate(work, plan) { error("Cancelled plan invoked") }
        assertNull(builder.draft)
        assertNull(builder.generating)
        assertTrue(builder.issue!!.contains("cancelled"))
        builder.prepare(true)
        val next = requireNotNull(builder.generating)
        assertNotSame(plan, next)
        assertEquals(plan.brief, next.brief)
        builder.stopDesign(plan, true)
        assertSame(next, builder.generating)
        builder.stopDesign(next, false)
        builder.revise(words)
        builder.prepare(true)
        assertEquals(BusinessQuestion.PRICING, builder.clarification?.question)
    }

    @Test fun aLateFailureCannotReviveADisposedTool() = exercise { work, builder, plan ->
        builder.generate(work, plan) {
            work.home()
            throw IllegalArgumentException("untrusted output")
        }
        assertNull(builder.issue)
        assertNull(builder.draft)
        assertEquals("", builder.request)
    }
}
