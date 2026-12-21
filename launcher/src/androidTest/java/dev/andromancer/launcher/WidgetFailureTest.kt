package dev.andromancer.launcher

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class WidgetFailureTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private class Host : AppointmentWidgets {
        var calls = 0
        var accept = false
        override fun launch(intent: Intent) = null
        override fun open(context: Context, store: AppStore, launch: WidgetLaunch): SavedApp = error("Unexpected open")
        override fun refresh(context: Context): Boolean {
            calls++
            if (!accept && calls % 2 == 0) error("Host unavailable")
            return accept
        }

        @Composable
        override fun Review(activity: ComponentActivity, work: Workspace, source: SavedDesign, close: () -> Unit) = Unit
    }

    private suspend fun CoroutineScope.settle() {
        val jobs = coroutineContext.job.children.toList()
        withTimeout(5_000) { jobs.joinAll() }
    }

    private fun run(block: suspend CoroutineScope.(AppStore, Workspace, Host) -> Unit) {
        AppStore(context, null).use { db ->
            runBlocking {
                val host = Host()
                val work = Workspace(db, this, PreferenceMemory(context), null, context, widgets = host)
                settle()
                block(db, work, host)
            }
        }
    }

    private fun warned(work: Workspace) {
        assertTrue("A committed change must warn about a stale Home widget",
            work.error?.contains("Home widget") == true)
    }

    @Test fun editingAndRestoringCommitOnceAndWarnAboutTheOldVersion() = run { db, work, host ->
        val app = db.create(localDefinition("Make a lap counter"))
        work.open(app.design())
        settle()
        work.edit()
        work.prompt = "Make it compact"
        work.propose(false)
        settle()
        assertEquals(Page.Preview, work.page)
        work.confirm()
        settle()
        val first = db.get(app.id)
        assertEquals(2, first.revision)
        assertEquals("compact", first.definition.layout)
        assertEquals(first, work.current)
        warned(work)
        work.previewVersion(1)
        settle()
        work.confirm()
        settle()
        assertEquals(3, db.get(app.id).revision)
        assertEquals(app.definition, db.get(app.id).definition)
        warned(work)
        assertEquals(2, host.calls)
    }

    @Test fun addingAFieldAndSavingAnEntryPreserveResultsWhenTheHostThrows() = run { db, work, host ->
        val app = db.create(parseForm(DATED_INVOICE))
        work.open(app.design())
        settle()
        work.edit()
        work.prompt = "Add a payment status to each invoice"
        work.propose(false)
        settle()
        assertEquals(Page.Preview, work.page)
        work.confirm()
        settle()
        assertEquals(2, db.get(app.id).revision)
        warned(work)
        val row = mapOf("customer" to "Sample", "job" to "Prints", "quantity" to "3.00",
            "price" to "1.25", "date" to "2026-02-03", "payment_status" to "Paid")
        var callbacks = 0
        work.formAction("insert", row) { callbacks++ }
        settle()
        assertEquals(1, callbacks)
        assertEquals(row, db.get(app.id).data.records.single())
        warned(work)
        assertEquals(2, host.calls)
    }

    @Test fun aSuccessfulRefreshClearsTheWarningAndKeepsTheCommittedCount() = run { db, work, host ->
        val app = db.create(localDefinition("Make a lap counter"))
        work.open(app.design())
        settle()
        work.act("increment")
        settle()
        assertEquals(1, db.get(app.id).data.count)
        warned(work)
        host.accept = true
        work.act("increment")
        settle()
        assertEquals(2, db.get(app.id).data.count)
        assertNull(work.error)
        assertEquals(2, host.calls)
    }

    @Test fun conversationalWriteStillNamesTheSavedAppAndWarnsOnlyOnFailure() = run { db, work, host ->
        val app = db.create(localDefinition("Make a shopping list"))
        assertTrue(work.submitCommand("Add tea to my Shopping List"))
        settle()
        assertEquals(listOf("tea"), db.get(app.id).data.items)
        assertTrue(work.reply?.contains("Shopping List") == true)
        assertTrue("Show the Home widget warning in the command result",
            work.reply?.contains("Home widget") == true)
        assertEquals(1, host.calls)
        host.accept = true
        assertTrue(work.submitCommand("Add milk to my Shopping List"))
        settle()
        assertEquals(listOf("tea", "milk"), db.get(app.id).data.items)
        assertFalse(work.reply?.contains("Home widget") == true)
        assertEquals(2, host.calls)
    }
}
