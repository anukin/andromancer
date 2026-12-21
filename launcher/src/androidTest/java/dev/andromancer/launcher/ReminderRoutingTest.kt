package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ReminderRoutingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun personalCanOfferAWeeklyInAppFollowUpWithoutReadingOrSendingInvoiceData() {
        AppStore(context, null).use { store ->
            val app = store.create(parseForm(PAYMENT_INVOICE))
            runBlocking {
                val work = Workspace(store, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue("Home did not handle the reminder", work.submitCommand(
                    "Remind me every Monday to follow up on unpaid invoices in Invoice status"))
                settled()
                assertNull(work.error)
                assertNotNull("Expected a reminder confirmation on Home", work.question)
                assertNull(work.questions.step)
                assertNull(work.reply)
                work.submitCommand("cancel")
                settled()
                assertNull(work.question)
                assertEquals(app, store.get(app.id))
            }
        }
    }
}
