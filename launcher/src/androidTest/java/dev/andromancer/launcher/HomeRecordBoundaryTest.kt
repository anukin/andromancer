package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HomeRecordBoundaryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun CoroutineScope.settled() = coroutineContext.job.children.toList().joinAll()

    @Test fun aSpendingQuestionCannotReturnTotalsBeforeTheUserApproves() {
        AppStore(context, null).use { db ->
            val tracker = db.create(localDefinition("Make an expense tracker"))
            val saved = db.act(AppCall(tracker.id, 1, "insert", mapOf(
                "category" to "Example", "date" to LocalDate.now().toString(), "amount" to "812.94")))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("How much did I spend today?"))
                settled()
                assertNull("An answer appeared before approval", work.reply)
                assertNull(work.error)
            }
            assertEquals(saved, db.get(tracker.id))
        }
    }

    @Test fun aMixedQuestionCannotBecomeAnExpenseEntry() {
        AppStore(context, null).use { db ->
            val tracker = db.create(localDefinition("Make an expense tracker"))
            runBlocking {
                val work = Workspace(db, this, PreferenceMemory(context), null, context)
                settled()
                assertTrue(work.submitCommand("I spent 20 on coffee how much did I spend today?"))
                settled()
                assertEquals("Mixed read and write inserted an expense", tracker, db.get(tracker.id))
            }
        }
    }
}
