package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class AppGenerationSelectedModelTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val business = "Build a business app called Elm. Track clients and visits. Keep invoices."
    private val businessOutput = "Elm|Clients|Visits|-|service|-|FEE"
    private val linked = "Make a salon app with clients and visits. Suggest fields. Total charge per client."
    private val linkedOutput = "name,phone|service,date,stylist"
    private val qwen = PhoneModel.entries.filter { it.label.startsWith("Qwen3 ") }

    private fun exercise(test: suspend (Workspace) -> Unit) {
        AppStore(context, null).use { store ->
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                val startup = coroutineContext.job.children.toList()
                withTimeout(5000) { startup.joinAll() }
                assertTrue(PhoneModel.QWEN3 in qwen)
                test(work)
                assertTrue(store.all().isEmpty())
            }
        }
    }

    private fun startBusiness(work: Workspace, model: PhoneModel): BusinessBuilder {
        work.home()
        work.phone = model
        assertTrue(work.submitCommand(business))
        val builder = work.tool as BusinessBuilder
        builder.answerPrice(requireNotNull(builder.clarification), BusinessPrice.HOURS)
        assertNotNull(model.label, builder.generating)
        return builder
    }

    @Test fun switchingBeforeGenerationRetiresThePlanWithoutInvokingTheEngine() = exercise { work ->
        val builder = startBusiness(work, PhoneModel.QWEN3)
        work.phone = PhoneModel.DROID
        builder.generate(work, requireNotNull(builder.generating)) { fail("Wrong engine"); businessOutput }
        assertNull("The old plan still shows a progress indicator", builder.generating)
        assertNull(builder.draft)
        builder.prepare(false)
        assertEquals("hours * rate", builder.draft?.design?.linked?.formula)
    }

    @Test fun switchedModelsCannotDeliverDraftsOrDiscardPricingAnswers() = exercise { work ->
        for (model in qwen) for (replacement in PhoneModel.entries - model) {
            val builder = startBusiness(work, model)
            builder.generate(work, requireNotNull(builder.generating)) {
                work.phone = replacement
                businessOutput
            }
            assertNull(builder.draft)
            builder.prepare(false)
            assertEquals("hours * rate", builder.draft?.design?.linked?.formula)
            assertFalse(requireNotNull(builder.draft).model)

            work.home()
            work.phone = model
            assertTrue(work.submitCommand(linked))
            val tool = work.tool as LinkedModelTool
            tool.generate(work) {
                work.phone = replacement
                linkedOutput
            }
            assertSame(tool, work.tool)
        }
    }

    @Test fun eachQwenSizeCanProposeBothDraftsAndNamesItsOwnMissingFile() = exercise { work ->
        for (model in qwen) {
            val builder = startBusiness(work, model)
            builder.generate(work, requireNotNull(builder.generating)) {
                throw IllegalArgumentException("Import ${model.label} first or switch to On device.")
            }
            assertEquals("Import ${model.label} again or use the built-in draft.", builder.issue)
            builder.prepare(true)
            builder.generate(work, requireNotNull(builder.generating)) { businessOutput }
            assertTrue(requireNotNull(builder.draft).model)
            assertEquals("hours * rate", builder.draft?.design?.linked?.formula)

            work.home()
            work.phone = model
            assertTrue(work.submitCommand(linked))
            (work.tool as LinkedModelTool).generate(work) { linkedOutput }
            assertEquals("charge", (work.tool as LinkedTool).reviewed?.linked?.formula)
        }
    }
}
