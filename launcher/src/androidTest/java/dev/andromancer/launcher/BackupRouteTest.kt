package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** These controls use only the Workspace API already available in the previous milestone. */
class BackupRouteTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun locally(input: String) {
        AppStore(context, null).use { db ->
            db.create(localDefinition(BOOK_EXAMPLE))
            db.create(parseForm(DATED_INVOICE))
            val before = db.all()
            runBlocking {
                val workspace = Workspace(db, this, PreferenceMemory(context), null, context) { _, _ ->
                    throw AssertionError("A local command reached the model")
                }
                suspend fun settled() {
                    val jobs = coroutineContext.job.children.toList()
                    withTimeout(5_000) { jobs.joinAll() }
                }
                settled()
                workspace.phone = PhoneModel.QWEN3
                assertTrue("Keep this request out of app search", workspace.submitCommand(input))
                settled()
                assertTrue("Show the local review", workspace.visible)
                assertNull("Do not route to a report", workspace.questions.step)
                assertNull(workspace.current)
                assertNull(workspace.entryStep)
                assertNull(workspace.error)
                workspace.endConversation()
                assertFalse(workspace.visible)
            }
            assertEquals(before, db.all())
        }
    }

    @Test fun backUp() = locally("Back up my apps")
    @Test fun restore() = locally("Restore my apps")
    @Test fun list() = locally("Show backups")
    @Test fun refuseExternal() = locally("Export my apps to email")
}
