package dev.andromancer.launcher

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Exercise both entry points without a model file or network. All records are isolated in memory. */
class CreationRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val empty = object : ContextWrapper(context) {
        override fun getFilesDir() = File(context.cacheDir, "unavailable-model-" + System.nanoTime())
    }

    private fun scenario(block: suspend CoroutineScope.(Workspace) -> Unit) {
        AppStore(context, null).use { db ->
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, empty)
                coroutineContext.job.children.toList().joinAll()
                block(work)
            }
            assertTrue(db.all().isEmpty())
        }
    }

    private suspend fun CoroutineScope.settled(work: Workspace) {
        coroutineContext.job.children.toList().joinAll()
        assertFalse(work.waiting)
    }

    @Test fun aHomeInvoiceRequestUsesTheSelectedModelAndPreservesThePrompt() = scenario { work ->
        work.phone = PhoneModel.DROID
        val request = "Make an invoice app with a private PDF per customer"
        assertFalse(work.submitCommand(request))
        assertTrue(creationRequest.containsMatchIn(request))
        work.create(request, false)
        settled(work)
        assertEquals(Page.Prompt, work.page)
        assertEquals(request, work.prompt)
        assertNull(work.proposal)
        assertTrue(work.error, work.error.orEmpty().startsWith("Import DroidSenior 7B"))
    }

    @Test fun theCreateButtonAlsoRecognizesFormsAndRespectsTheNextStandardRequest() = scenario { work ->
        work.phone = PhoneModel.DROID
        work.create("", false)
        work.prompt = "A repeating 35 second timer with 15 seconds of rest"
        work.propose(false)
        settled(work)
        assertTrue(work.error, work.error.orEmpty().startsWith("Import DroidSenior 7B"))
        work.prompt = "Make a period tracker with ability to mark period and then estimate next period based on that"
        work.propose(false)
        settled(work)
        assertEquals(Page.Preview, work.page)
        assertEquals(periodTracker(), work.proposal)
        assertNull(work.error)
    }

    @Test fun aMissingModelOffersSamplesWithoutSavingAnUnrelatedApp() = scenario { work ->
        work.create("Create a monthly booking calendar", false)
        settled(work)
        assertEquals(Page.Prompt, work.page)
        assertTrue(work.error, work.error.orEmpty().contains("Custom design"))
        assertNull(work.proposal)
    }

    @Test fun aSalonGetsAnInertLinkedBookEvenWhenModelDesignIsUnavailable() = scenario { work ->
        work.phone = PhoneModel.DROID
        work.create(BOOK_EXAMPLE, false)
        settled(work)
        assertNull(work.error)
        assertEquals(Page.Preview, work.page)
        assertEquals(AppointmentSpec(BookingType.SALON), work.proposal!!.appointments)
        assertNull(work.current)
        assertTrue(work.store.all().isEmpty())
    }

    @Test fun unsupportedActionsAndImplicitDesignLinesStayOutOfInference() = scenario { work ->
        work.phone = PhoneModel.DROID
        for (request in listOf("Create a log and send a text to each customer",
            "Make a calendar to notify clients before an appointment")) {
            work.create(request, false)
            settled(work)
            assertTrue(work.error, work.error.orEmpty().contains("cannot"))
            assertEquals(Page.Prompt, work.page)
            assertNull(work.proposal)
        }
        work.create("Make a timer|timer|5,10", false)
        settled(work)
        assertFalse(work.error.orEmpty().contains("Import"))
        assertNull(work.proposal)
    }

    @Test fun editingTheLineIsAnExplicitUnsavedRoundTrip() = scenario { work ->
        val line = "Workshop|timer|135,45"
        work.create("", false)
        work.custom = true
        work.prompt = line
        work.propose(false)
        settled(work)
        assertEquals(Page.Preview, work.page)
        assertEquals(parseForm(line), work.proposal)
        work.editDesignLine()
        assertEquals(Page.Prompt, work.page)
        assertTrue(work.custom)
        assertEquals(line, work.prompt)
        assertNull(work.proposal)
        val edited = "Workshop|timer|45,15"
        work.prompt = edited
        work.propose(false)
        settled(work)
        assertEquals(parseForm(edited), work.proposal)
        work.home()
        assertFalse(work.custom)
    }
}
