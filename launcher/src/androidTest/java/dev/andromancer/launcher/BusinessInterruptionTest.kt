package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class BusinessInterruptionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val request = "Build a business app called Moss. Track clients and visits. Keep invoices."

    private fun exercise(check: suspend CoroutineScope.(Workspace, BusinessBuilder) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                val startup = coroutineContext.job.children.toList()
                withTimeout(5000) { startup.joinAll() }
                work.phone = PhoneModel.QWEN3
                assertTrue(work.submitCommand(request))
                val builder = work.tool as BusinessBuilder
                builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.HOURS)
                check(work, builder)
                assertTrue(store.all().isEmpty())
            }
        }
    }

    @Test fun interruptedDesignKeepsAnswersAndRequiresAnExplicitChoice() = exercise { work, builder ->
        val plan = requireNotNull(builder.generating)
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            builder.generate(work, plan) { awaitCancellation() }
        }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertNull(builder.generating)
        assertNull(builder.draft)
        assertEquals(request, builder.request)
        builder.prepare(false)
        assertNull("A cancelled generation lost the selected hourly price", builder.clarification)
        val review = requireNotNull(builder.draft)
        assertFalse(review.model)
        assertEquals("hours * rate", review.design.linked?.formula)
        assertNull(builder.proof)
        assertEquals(PhoneModel.QWEN3, work.phone)
    }

    @Test fun anUnexpectedEngineMessageNeverReachesTheOwnerOrSavesARecord() = exercise { work, builder ->
        builder.generate(work, requireNotNull(builder.generating)) {
            throw IllegalArgumentException("unexpected private diagnostic for Moss Test")
        }
        assertNull(builder.draft)
        val message = requireNotNull(builder.issue)
        assertFalse(message.contains("private diagnostic"))
        assertTrue(message.contains("built-in draft"))
        builder.prepare(true)
        assertEquals(BusinessPrice.HOURS, builder.generating?.brief?.pricing)
    }
}
