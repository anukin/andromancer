package dev.andromancer.launcher

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** These controls use only the Workspace API already available in the previous milestone. */
class LinkedRouteTest {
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

    @Test fun customersWithCalculatedOrders() = locally("Make an app called Studio with customers and orders. Customers have name and phone. Orders have item, quantity and price. Total quantity times price per customer.")
    @Test fun projectsWithWorkHours() = locally("Build an app called Projects with projects and tasks. Projects have name. Tasks have description, hours and rate. Total hours times rate per project.")
    @Test fun openTheEditor() = locally("Design linked app")
    @Test fun unsupportedComposite() = locally("Make a linked app with parent screen projects and child screen tasks then email it")
}
